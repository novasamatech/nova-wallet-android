package io.novafoundation.nova.feature_assets.presentation.swap.asset

import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId

internal class SwapNetworkSelectionState(private var networks: List<SwapNetworkFilter>) {

    class Changes(val added: Set<ChainId>, val removed: Set<ChainId>)

    private val edits = mutableMapOf<ChainId, Boolean>()

    val items: List<SwapNetworkFilter>
        get() = networks.map { it.copy(selected = edits[it.chainId] ?: it.selected) }

    val changes: Changes
        get() = Changes(
            added = edits.filterValues { it }.keys.toSet(),
            removed = edits.filterValues { !it }.keys.toSet()
        )

    fun toggle(chainId: ChainId) {
        val network = networks.firstOrNull { it.chainId == chainId } ?: return
        val selected = !(edits[chainId] ?: network.selected)
        if (selected == network.selected) {
            edits.remove(chainId)
        } else {
            edits[chainId] = selected
        }
    }

    fun updateNetworks(networks: List<SwapNetworkFilter>) {
        this.networks = networks
    }
}
