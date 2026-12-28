package io.novafoundation.nova.runtime.multiNetwork.chain.mappers

import io.novafoundation.nova.common.utils.Urls
import io.novafoundation.nova.core_db.model.chain.ChainNodeLocal
import io.novafoundation.nova.core_db.model.chain.NodeSelectionPreferencesLocal
import io.novafoundation.nova.runtime.ethereum.BASE_PUBLIC_WSS_URL
import io.novafoundation.nova.runtime.ethereum.ETHEREUM_PUBLIC_RPC_URL
import io.novafoundation.nova.runtime.ethereum.ETHEREUM_PUBLIC_WSS_URL
import io.novafoundation.nova.runtime.ext.ChainIds
import io.novafoundation.nova.runtime.ext.isHttps
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain.Nodes.NodeSelectionStrategy

internal fun mapChainNodesFromLocal(
    chainId: ChainId,
    chainSource: Chain.Source,
    nodesLocal: List<ChainNodeLocal>,
    autoBalanceStrategy: Chain.Nodes.AutoBalanceStrategy,
    nodeSelectionPreferences: NodeSelectionPreferencesLocal?
): Chain.Nodes {
    val publicWssUrl = when {
        chainSource != Chain.Source.DEFAULT -> null
        chainId == ChainIds.ETHEREUM -> ETHEREUM_PUBLIC_WSS_URL
        chainId == ChainIds.BASE -> BASE_PUBLIC_WSS_URL
        else -> null
    }
    val removedNodes = if (publicWssUrl != null) nodesLocal.filter { it.isBuiltInInfuraNode() } else emptyList()
    val nodes = nodesLocal.sortedBy { it.orderId }
        .filterNot { it in removedNodes }
        .map { node ->
            Chain.Node(
                chainId = node.chainId,
                unformattedUrl = node.url,
                name = node.name,
                orderId = node.orderId,
                isCustom = node.source == ChainNodeLocal.Source.CUSTOM
            )
        }

    val availableNodes = buildList {
        addAll(nodes)
        if (publicWssUrl == null) return@buildList

        // TODO(NW-2490): Remove this fallback once released configs and cached lists always supply public WSS nodes.
        val needsPublicWss = nodes.none { !it.isCustom && it.connectionType == Chain.Node.ConnectionType.WSS }
        if (needsPublicWss && nodes.none { it.unformattedUrl.trimEnd('/') == publicWssUrl }) {
            add(publicNode(chainId, publicWssUrl))
        }

        // Keep reads on HTTPS even with a legacy WSS-only cache. SDK 2.12 delivers mixed batches despite a per-item DROP.
        if (chainId == ChainIds.ETHEREUM && nodes.none { it.isHttps }) {
            add(publicNode(chainId, ETHEREUM_PUBLIC_RPC_URL))
        }
    }

    val selectedUrl = nodeSelectionPreferences?.selectedUnformattedWssNodeUrl
    val removedSelection = publicWssUrl != null && selectedUrl != null && selectedUrl.isInfuraUrl() &&
        nodes.none { it.isCustom && it.unformattedUrl == selectedUrl }
    val selection = if (selectedUrl != null && nodeSelectionPreferences?.autoBalanceEnabled == false && !removedSelection) {
        NodeSelectionStrategy.SelectedNode(selectedUrl)
    } else {
        NodeSelectionStrategy.AutoBalance
    }

    return Chain.Nodes(
        autoBalanceStrategy = autoBalanceStrategy,
        wssNodeSelectionStrategy = selection,
        nodes = availableNodes
    )
}

private fun publicNode(chainId: ChainId, url: String) = Chain.Node(
    chainId = chainId,
    unformattedUrl = url,
    name = "PublicNode",
    orderId = Int.MAX_VALUE,
    isCustom = false
)

private fun ChainNodeLocal.isBuiltInInfuraNode(): Boolean {
    return source == ChainNodeLocal.Source.DEFAULT && url.isInfuraUrl()
}

private fun String.isInfuraUrl(): Boolean {
    val httpUrl = replaceFirst("wss://", "https://").replaceFirst("ws://", "http://")
    val host = runCatching { Urls.hostOf(httpUrl).lowercase() }.getOrNull() ?: return false
    return host == "infura.io" || host.endsWith(".infura.io")
}
