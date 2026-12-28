package io.novafoundation.nova.runtime.multiNetwork.connection

import android.util.Log
import io.novafoundation.nova.common.utils.LOG_TAG
import io.novafoundation.nova.common.utils.share
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.connection.NodeConnectionStrategy.ErrorAction
import io.novafoundation.nova.runtime.multiNetwork.connection.autobalance.NodeAutobalancer
import io.novasama.substrate_sdk_android.wsrpc.SocketService
import io.novasama.substrate_sdk_android.wsrpc.interceptor.WebSocketResponseInterceptor
import io.novasama.substrate_sdk_android.wsrpc.interceptor.WebSocketResponseInterceptor.ResponseDelivery
import io.novasama.substrate_sdk_android.wsrpc.networkStateFlow
import io.novasama.substrate_sdk_android.wsrpc.response.RpcResponse
import io.novasama.substrate_sdk_android.wsrpc.state.SocketStateMachine.State
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ChainConnection internal constructor(
    val socketService: SocketService,
    private val externalRequirementFlow: Flow<ExternalRequirement>,
    private val nodeAutobalancer: NodeAutobalancer,
    initialChain: Chain,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val connectionStrategy: NodeConnectionStrategy = DefaultNodeConnectionStrategy
) : CoroutineScope by CoroutineScope(dispatcher),
    WebSocketResponseInterceptor {

    enum class ExternalRequirement {
        ALLOWED, STOPPED
    }

    val state = socketService.networkStateFlow()
        .stateIn(scope = this, started = SharingStarted.Eagerly, initialValue = State.Disconnected)

    private val responseRequiresNodeChangeFlow = MutableSharedFlow<Unit>(replay = 0, extraBufferCapacity = 1)

    private val nodeChangeSignal = merge(
        state.nodeChangeEvents(),
        responseRequiresNodeChangeFlow
    ).shareIn(scope = this, started = SharingStarted.Eagerly)

    private val backgroundRequests = MutableStateFlow(0)

    private val chain = MutableStateFlow(initialChain)

    private val availableNodes = chain.map { it.nodes }
        .distinctUntilChanged()
        .share(SharingStarted.Eagerly)

    private val selectedNode = nodeAutobalancer.connectionUrlFlow(
        chainId = initialChain.id,
        changeConnectionEventFlow = nodeChangeSignal,
        availableNodesFlow = availableNodes,
    ).share(SharingStarted.Eagerly)

    private val activeNode = MutableStateFlow<NodeWithSaturatedUrl?>(null)

    val currentUrl = combine(selectedNode, activeNode) { selected, active -> active ?: selected }

    suspend fun setup() {
        socketService.setInterceptor(this)

        val firstNode = selectedNode.first() ?: return
        socketService.start(firstNode.saturatedUrl, remainPaused = true)

        val active = combine(
            externalRequirementFlow,
            backgroundRequests
        ) { requirement, requests ->
            requirement == ExternalRequirement.ALLOWED || requests > 0
        }
            .distinctUntilChanged()

        observeCurrentNode(active)
    }

    /** Keeps this chain's socket available until the caller cancels the background request. */
    suspend fun keepActiveInBackground() {
        backgroundRequests.update { it + 1 }
        try {
            awaitCancellation()
        } finally {
            backgroundRequests.update { it - 1 }
        }
    }

    private fun observeCurrentNode(active: Flow<Boolean>) = launch {
        active.collectLatest { enabled ->
            if (!enabled) {
                activeNode.value = null
                socketService.pause()
                return@collectLatest
            }

            selectedNode.filterNotNull().collectLatest { selected ->
                connectionStrategy.connectionFlow(chain.value, selected).collect { target ->
                    val newRoute = target.saturatedUrl != selected.saturatedUrl
                    val previousUrl = activeNode.value?.saturatedUrl ?: actualUrl()
                    activeNode.value = target
                    if (newRoute || previousUrl != target.saturatedUrl) {
                        socketService.switchUrl(target.saturatedUrl)
                    }
                    socketService.resume()
                }
            }
        }
    }

    fun updateChain(chain: Chain) {
        this.chain.value = chain
    }

    fun finish() {
        cancel()

        socketService.stop()
    }

    private suspend fun actualUrl(): String? {
        return when (val stateSnapshot = state.first()) {
            is State.WaitingForReconnect -> stateSnapshot.url
            is State.Connecting -> stateSnapshot.url
            is State.Connected -> stateSnapshot.url
            State.Disconnected -> null
            is State.Paused -> stateSnapshot.url
        }
    }

    private fun Flow<State>.nodeChangeEvents(): Flow<Unit> {
        return mapNotNull { stateValue ->
            Unit.takeIf { stateValue.needsAutobalance() }
        }
    }

    private fun State.needsAutobalance() = this is State.WaitingForReconnect && attempt > 1

    override fun onRpcResponseReceived(rpcResponse: RpcResponse): ResponseDelivery {
        val code = rpcResponse.error?.code ?: return ResponseDelivery.DELIVER_TO_SENDER
        return when (connectionStrategy.onRpcError(code)) {
            ErrorAction.DELIVER -> ResponseDelivery.DELIVER_TO_SENDER
            ErrorAction.RETRY_PENDING -> ResponseDelivery.DROP
            ErrorAction.SWITCH_NODE -> {
                Log.d(LOG_TAG, "RPC rate limit reached, switching nodes")
                responseRequiresNodeChangeFlow.tryEmit(Unit)
                ResponseDelivery.DROP
            }
        }
    }
}
