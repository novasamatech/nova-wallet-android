package io.novafoundation.nova.runtime.ethereum

import io.novafoundation.nova.runtime.ext.selectedUnformattedWssNodeUrlOrNull
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novasama.substrate_sdk_android.wsrpc.SocketService
import kotlinx.coroutines.delay
import io.novafoundation.nova.runtime.multiNetwork.connection.DefaultNodeConnectionStrategy
import io.novafoundation.nova.runtime.multiNetwork.connection.NodeConnectionStrategy
import io.novafoundation.nova.runtime.multiNetwork.connection.NodeConnectionStrategy.ErrorAction
import io.novafoundation.nova.runtime.multiNetwork.connection.NodeWithSaturatedUrl
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

internal class EvmRpcConnectionStrategy(
    private val socketFactory: EvmRpcWebSocketFactory,
    private val socketService: SocketService
) : NodeConnectionStrategy {

    @Volatile
    private var usingProxy = false

    override fun connectionFlow(chain: Chain, node: NodeWithSaturatedUrl): Flow<NodeWithSaturatedUrl> = flow {
        val selected = chain.selectedUnformattedWssNodeUrlOrNull
        if (selected != null) {
            if (chain.nodes.nodes.any { it.unformattedUrl == selected }) {
                emit(node)
                return@flow
            }

            socketService.pause()
            if (socketFactory.configuredNode().unformattedUrl != selected) {
                emit(node)
                return@flow
            }
        }

        val fallback = node.saturatedUrl.takeIf { selected == null }
        while (true) {
            try {
                socketFactory.useProxy(
                    socketService = socketService,
                    fallback = fallback
                ) { proxy ->
                    usingProxy = true
                    emit(proxy)
                }
            } finally {
                usingProxy = false
            }

            if (selected == null) {
                emit(node)
                return@flow
            }

            socketService.pause()
            delay(RPC_RECONNECT_DELAY_MILLIS)
        }
    }

    override fun onRpcError(code: Int): ErrorAction {
        val action = DefaultNodeConnectionStrategy.onRpcError(code)
        if (usingProxy && (action == ErrorAction.SWITCH_NODE || isProxyUnavailable(code))) {
            socketFactory.upstreamFailed(code)
            return ErrorAction.RETRY_PENDING
        }

        return action
    }
}
