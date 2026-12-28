package io.novafoundation.nova.runtime.multiNetwork.connection

import io.novafoundation.nova.common.data.network.rpc.SocketServiceFactory
import io.novafoundation.nova.runtime.ethereum.EvmRpcConnectionStrategy
import io.novafoundation.nova.runtime.ethereum.EvmRpcWebSocketFactory
import io.novafoundation.nova.runtime.ethereum.supportsRpcProxy
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.connection.autobalance.NodeAutobalancer
import javax.inject.Provider
import kotlinx.coroutines.flow.Flow

class ChainConnectionFactory(
    private val externalRequirementFlow: Flow<ChainConnection.ExternalRequirement>,
    private val nodeAutobalancer: NodeAutobalancer,
    private val socketServiceFactory: SocketServiceFactory,
    private val proxySocketFactoryProvider: Provider<EvmRpcWebSocketFactory>
) {

    suspend fun create(chain: Chain): ChainConnection {
        val proxySocketFactory = if (chain.supportsRpcProxy()) proxySocketFactoryProvider.get() else null
        val socketFactory = proxySocketFactory ?: socketServiceFactory.webSocketFactory
        val socketService = socketServiceFactory.create(socketFactory)
        val connectionStrategy = if (proxySocketFactory != null) {
            EvmRpcConnectionStrategy(socketFactory = proxySocketFactory, socketService = socketService)
        } else {
            DefaultNodeConnectionStrategy
        }
        val connection = ChainConnection(
            socketService = socketService,
            externalRequirementFlow = externalRequirementFlow,
            nodeAutobalancer = nodeAutobalancer,
            initialChain = chain,
            connectionStrategy = connectionStrategy
        )

        connection.setup()

        return connection
    }
}
