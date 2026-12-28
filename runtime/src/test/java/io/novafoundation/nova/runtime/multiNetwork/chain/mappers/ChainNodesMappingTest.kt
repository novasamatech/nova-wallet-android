package io.novafoundation.nova.runtime.multiNetwork.chain.mappers

import io.novafoundation.nova.core_db.model.chain.ChainNodeLocal
import io.novafoundation.nova.core_db.model.chain.NodeSelectionPreferencesLocal
import io.novafoundation.nova.runtime.ethereum.BASE_PUBLIC_WSS_URL
import io.novafoundation.nova.runtime.ethereum.ETHEREUM_PUBLIC_RPC_URL
import io.novafoundation.nova.runtime.ethereum.ETHEREUM_PUBLIC_WSS_URL
import io.novafoundation.nova.runtime.ext.ChainIds
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChainNodesMappingTest {

    @Test
    fun `legacy Ethereum nodes lose provider keys and gain public subscriptions`() {
        val nodes = listOf(
            node(ETHEREUM_PUBLIC_RPC_URL),
            node("https://1rpc.io/eth"),
            node("wss://mainnet.infura.io/ws/v3/{INFURA_API_KEY}"),
            node("wss://mainnet.infura.io/ws/v3/retired-test-key"),
            node("https://mainnet.infura.io/v3/retired-test-key")
        )

        val mapped = mapNodes(ChainIds.ETHEREUM, nodes)

        assertEquals(
            listOf(ETHEREUM_PUBLIC_RPC_URL, "https://1rpc.io/eth", ETHEREUM_PUBLIC_WSS_URL),
            mapped.nodes.map { it.unformattedUrl }
        )
        assertTrue(mapped.nodes.none { it.isCustom })
    }

    @Test
    fun `Base retains its configured public websocket without duplicates`() {
        val nodes = listOf(
            node("https://base.example", chainId = ChainIds.BASE),
            node(BASE_PUBLIC_WSS_URL, chainId = ChainIds.BASE),
            node("wss://base-mainnet.infura.io/ws/v3/retired-test-key", chainId = ChainIds.BASE)
        )

        val mapped = mapNodes(ChainIds.BASE, nodes)

        assertEquals(nodes.take(2).map { it.url }, mapped.nodes.map { it.unformattedUrl })
    }

    @Test
    fun `new configured public subscriptions are used as supplied`() {
        val nodes = listOf(node("wss://eth.drpc.org"), node(ETHEREUM_PUBLIC_RPC_URL))

        val mapped = mapNodes(ChainIds.ETHEREUM, nodes)

        assertEquals(nodes.map { it.url }, mapped.nodes.map { it.unformattedUrl })
    }

    @Test
    fun `selected legacy provider falls back to automatic selection even after node removal`() {
        val selectedUrl = "wss://mainnet.infura.io/ws/v3/{INFURA_API_KEY}"
        val preferences = NodeSelectionPreferencesLocal(chainId = ChainIds.ETHEREUM, autoBalanceEnabled = false, selectedNodeUrl = selectedUrl)

        listOf(emptyList(), listOf(node(selectedUrl))).forEach { nodes ->
            val mapped = mapNodes(ChainIds.ETHEREUM, nodes, preferences)

            assertEquals(Chain.Nodes.NodeSelectionStrategy.AutoBalance, mapped.wssNodeSelectionStrategy)
        }
    }

    @Test
    fun `custom Infura node and manual selection remain available`() {
        val custom = node("wss://mainnet.infura.io/ws/v3/customer-test-key", custom = true)
        val preferences = NodeSelectionPreferencesLocal(chainId = ChainIds.ETHEREUM, autoBalanceEnabled = false, selectedNodeUrl = custom.url)

        val mapped = mapNodes(ChainIds.ETHEREUM, listOf(custom), preferences)

        assertEquals(custom.url, mapped.nodes.first().unformattedUrl)
        assertTrue(mapped.nodes.first().isCustom)
        assertEquals(custom.url, (mapped.wssNodeSelectionStrategy as Chain.Nodes.NodeSelectionStrategy.SelectedNode).unformattedNodeUrl)
    }

    @Test
    fun `custom public endpoint is not duplicated by fallback`() {
        val custom = node("$ETHEREUM_PUBLIC_WSS_URL/", custom = true)

        val mapped = mapNodes(ChainIds.ETHEREUM, listOf(custom))

        val wss = mapped.nodes.single { it.connectionType == Chain.Node.ConnectionType.WSS }
        assertTrue(wss.isCustom)
    }

    @Test
    fun `other networks and similarly named domains keep their nodes and selection`() {
        val otherChain = "other-chain"
        val infura = node("wss://mainnet.infura.io/ws/v3/retired-test-key", chainId = otherChain)
        val preferences = NodeSelectionPreferencesLocal(chainId = otherChain, autoBalanceEnabled = false, selectedNodeUrl = infura.url)

        val mapped = mapNodes(otherChain, listOf(infura), preferences)
        val similar = mapNodes(ChainIds.ETHEREUM, listOf(node("wss://mainnet.infura.io.example/ws")))

        assertEquals(listOf(infura.url), mapped.nodes.map { it.unformattedUrl })
        assertEquals(infura.url, (mapped.wssNodeSelectionStrategy as Chain.Nodes.NodeSelectionStrategy.SelectedNode).unformattedNodeUrl)
        assertEquals("wss://mainnet.infura.io.example/ws", similar.nodes.first().unformattedUrl)
    }

    @Test
    fun `a custom network with the Ethereum id keeps only its own nodes`() {
        val custom = node("wss://custom.example", custom = true)
        val mapped = mapChainNodesFromLocal(
            chainId = ChainIds.ETHEREUM,
            chainSource = Chain.Source.CUSTOM,
            nodesLocal = listOf(custom),
            autoBalanceStrategy = Chain.Nodes.AutoBalanceStrategy.UNIFORM,
            nodeSelectionPreferences = null
        )

        assertEquals(listOf(custom.url), mapped.nodes.map { it.unformattedUrl })
    }

    @Test
    fun `remaining nodes preserve order and balance strategy`() {
        val nodes = listOf(node("wss://last.example", orderId = 5), node("https://first.example", orderId = 1))

        val mapped = mapNodes(ChainIds.ETHEREUM, nodes)

        assertEquals(nodes.reversed().map { it.url }, mapped.nodes.map { it.unformattedUrl })
        assertEquals(Chain.Nodes.AutoBalanceStrategy.UNIFORM, mapped.autoBalanceStrategy)
    }

    private fun mapNodes(
        chainId: String,
        nodes: List<ChainNodeLocal>,
        preferences: NodeSelectionPreferencesLocal? = null
    ): Chain.Nodes = mapChainNodesFromLocal(
        chainId = chainId,
        chainSource = Chain.Source.DEFAULT,
        nodesLocal = nodes,
        autoBalanceStrategy = Chain.Nodes.AutoBalanceStrategy.UNIFORM,
        nodeSelectionPreferences = preferences
    )

    private fun node(
        url: String,
        chainId: String = ChainIds.ETHEREUM,
        custom: Boolean = false,
        orderId: Int = 0
    ) = ChainNodeLocal(
        chainId = chainId,
        url = url,
        name = "Test node",
        orderId = orderId,
        source = if (custom) ChainNodeLocal.Source.CUSTOM else ChainNodeLocal.Source.DEFAULT
    )
}
