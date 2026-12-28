package io.novafoundation.nova.runtime.multiNetwork.connection.node.healthState

import io.novafoundation.nova.runtime.ethereum.EvmRpcWebSocketFactory
import io.novafoundation.nova.runtime.ethereum.Web3ApiFactory
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.connection.ConnectionSecrets
import java.io.IOException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val PROBE_TIMEOUT_MILLIS = 10_000L

internal class EvmRpcNodeHealthStateTester(
    private val node: Chain.Node,
    private val connectionSecrets: ConnectionSecrets,
    private val web3ApiFactory: Web3ApiFactory,
    private val socketFactory: EvmRpcWebSocketFactory
) : NodeHealthStateTester {

    override suspend fun testNodeHealthState(): Result<Long> {
        return channelFlow<Result<Long>> {
            val socketService = socketFactory.createSocketService()
            socketFactory.useProxy(
                socketService = socketService,
                fallback = null
            ) { target ->
                if (target.node != node) return@useProxy
                launch {
                    val tester = EthereumNodeHealthStateTester(
                        node = node,
                        connectionSecrets = connectionSecrets,
                        web3ApiFactory = web3ApiFactory,
                        socketService = socketService,
                        coroutineScope = this
                    )
                    val result = withTimeoutOrNull(
                        PROBE_TIMEOUT_MILLIS
                    ) { tester.testNodeHealthState() }
                    send(result ?: Result.failure(IOException("RPC probe timed out")))
                }
            }
            coroutineContext.cancelChildren()
        }.firstOrNull() ?: Result.failure(IOException("RPC probe unavailable"))
    }
}
