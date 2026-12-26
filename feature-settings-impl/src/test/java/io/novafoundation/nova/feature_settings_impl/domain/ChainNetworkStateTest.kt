package io.novafoundation.nova.feature_settings_impl.domain

import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountInteractor
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain.Nodes.NodeSelectionStrategy
import io.novafoundation.nova.runtime.multiNetwork.connection.ChainConnection
import io.novafoundation.nova.runtime.multiNetwork.connection.NodeWithSaturatedUrl
import io.novafoundation.nova.runtime.multiNetwork.connection.node.healthState.NodeHealthStateTester
import io.novafoundation.nova.runtime.multiNetwork.connection.node.healthState.NodeHealthStateTesterFactory
import io.novafoundation.nova.runtime.repository.ChainRepository
import io.novafoundation.nova.test_shared.argThat
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.test_shared.whenever
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

class ChainNetworkStateTest {

    private val publicNode = Chain.Node(chainId = "eth", unformattedUrl = "wss://public.test", name = "Public", orderId = 0, isCustom = false)

    private val nova = publicNode.copy(unformattedUrl = "wss://infra.test", name = "Nova")

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val connection = mock(ChainConnection::class.java)

    private val chain = mock(Chain::class.java)

    private val testerFactory = mock(NodeHealthStateTesterFactory::class.java)

    private val chainRepository = mock(ChainRepository::class.java)

    private val accountInteractor = mock(AccountInteractor::class.java)

    private val analyticsService = mock(AnalyticsService::class.java)

    private val interactor = RealNetworkManagementChainInteractor(
        chainRegistry = chainRegistry,
        nodeHealthStateTesterFactory = testerFactory,
        chainRepository = chainRepository,
        accountInteractor = accountInteractor,
        analyticsService = analyticsService
    )

    @Test
    fun `manual and automatic modes show both measured nodes`() = runBlocking {
        val tester = object : NodeHealthStateTester {
            override suspend fun testNodeHealthState() = Result.success(42L)
        }
        whenever(testerFactory.create(chain, nova, this)).thenReturn(tester)
        whenever(testerFactory.create(chain, publicNode, this)).thenReturn(tester)
        for (strategy in listOf(NodeSelectionStrategy.AutoBalance, NodeSelectionStrategy.SelectedNode(publicNode.unformattedUrl))) {
            setupChain(strategy, publicNode)
            val state = interactor.chainStateFlow("eth", this).first { state ->
                state.nodeHealthStates.all { it.state is NodeHealthState.State.Connected }
            }
            assertEquals(listOf(nova, publicNode), state.nodeHealthStates.map { it.node })
            assertEquals(42L, (state.nodeHealthStates.first().state as NodeHealthState.State.Connected).ms)
        }
        verifyNoInteractions(analyticsService)
    }

    @Test
    fun `disabling auto balance keeps Nova when it is active`() = runBlocking {
        setupChain(NodeSelectionStrategy.AutoBalance, nova)
        interactor.toggleAutoBalance("eth")

        verify(chainRegistry).setWssNodeSelectionStrategy(
            eq("eth"),
            argThat { it is NodeSelectionStrategy.SelectedNode && it.unformattedNodeUrl == nova.unformattedUrl }
        )
        verify(analyticsService).track(argThat { it is AnalyticsEvent.NetworkAutoBalanceChanged && it.properties == mapOf("enabled" to false) })
    }

    @Test
    fun `manual selection tracks no node address`() = runBlocking {
        interactor.selectNode("eth", nova.unformattedUrl)
        verify(analyticsService).track(AnalyticsEvent.NetworkNodeSelected)
        assertEquals(emptyMap<String, Any>(), AnalyticsEvent.NetworkNodeSelected.properties)
    }

    private suspend fun setupChain(strategy: NodeSelectionStrategy, active: Chain.Node) {
        val nodes = Chain.Nodes(
            autoBalanceStrategy = Chain.Nodes.AutoBalanceStrategy.ROUND_ROBIN,
            wssNodeSelectionStrategy = strategy,
            nodes = listOf(publicNode)
        )
        val current = NodeWithSaturatedUrl(node = active, saturatedUrl = active.unformattedUrl)
        whenever(chain.id).thenReturn("eth")
        whenever(chain.nodes).thenReturn(nodes)
        whenever(chain.connectionState).thenReturn(Chain.ConnectionState.FULL_SYNC)
        whenever(chainRegistry.getChain("eth")).thenReturn(chain)
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(mapOf("eth" to chain)))
        whenever(chainRegistry.getConnectionOrNull("eth")).thenReturn(connection)
        whenever(chainRegistry.selectableWssNodes(chain)).thenReturn(flowOf(listOf(nova, publicNode)))
        whenever(connection.currentUrl).thenReturn(flowOf(current))
    }
}
