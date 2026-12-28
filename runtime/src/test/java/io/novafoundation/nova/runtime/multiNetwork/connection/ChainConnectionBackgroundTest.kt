package io.novafoundation.nova.runtime.multiNetwork.connection

import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.connection.ChainConnection.ExternalRequirement
import io.novafoundation.nova.runtime.multiNetwork.connection.autobalance.NodeAutobalancer
import io.novafoundation.nova.test_shared.any
import io.novasama.substrate_sdk_android.wsrpc.SocketService
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

@OptIn(ExperimentalCoroutinesApi::class)
class ChainConnectionBackgroundTest {

    @Test
    fun `stopped socket stays active until all background requests are released`() = runTest {
        val requirements = MutableStateFlow(ExternalRequirement.STOPPED)
        val socket = mock(SocketService::class.java)
        val balancer = mock(NodeAutobalancer::class.java)
        val chain = mock(Chain::class.java).apply { `when`(id).thenReturn("ethereum") }
        val node = NodeWithSaturatedUrl(mock(Chain.Node::class.java), "wss://node.example")
        `when`(balancer.connectionUrlFlow(any(), any(), any())).thenReturn(flowOf(node))
        val dispatcher = StandardTestDispatcher(testScheduler)
        val connection = ChainConnection(socket, requirements, balancer, chain, dispatcher)

        try {
            connection.setup()
            runCurrent()
            verify(socket).pause()
            verify(socket, never()).resume()

            val first = backgroundScope.launch { connection.keepActiveInBackground() }
            val second = backgroundScope.launch { connection.keepActiveInBackground() }
            runCurrent()
            verify(socket).resume()

            first.cancelAndJoin()
            runCurrent()
            verify(socket, times(1)).pause()
            second.cancelAndJoin()
            runCurrent()
            verify(socket, times(2)).pause()

            requirements.value = ExternalRequirement.ALLOWED
            runCurrent()
            verify(socket, times(2)).resume()
        } finally {
            connection.finish()
        }
    }
}
