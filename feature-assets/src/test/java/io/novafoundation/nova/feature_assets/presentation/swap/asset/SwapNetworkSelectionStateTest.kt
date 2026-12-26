package io.novafoundation.nova.feature_assets.presentation.swap.asset

import io.novafoundation.nova.common.utils.images.Icon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwapNetworkSelectionStateTest {

    @Test
    fun `active ticks are unchanged until the user edits them`() {
        val selection = SwapNetworkSelectionState(listOf(network("hub", selected = true)))

        assertEquals(emptySet<String>(), selection.changes.added)
        assertEquals(emptySet<String>(), selection.changes.removed)
        assertTrue(selection.items.single().selected)
    }

    @Test
    fun `toggling a network twice leaves no change`() {
        val selection = SwapNetworkSelectionState(listOf(network("hub", selected = true), network("hydra", selected = false)))

        selection.toggle("hub")
        selection.toggle("hub")
        selection.toggle("hydra")
        selection.toggle("hydra")

        assertTrue(selection.changes.added.isEmpty())
        assertTrue(selection.changes.removed.isEmpty())
    }

    @Test
    fun `late networks inherit active ticks and preserve edits across disappearance and recovery`() {
        val hub = network("hub", selected = true)
        val hydra = network("hydra", selected = false)
        val selection = SwapNetworkSelectionState(listOf(hub, hydra))
        selection.toggle("hydra")
        selection.updateNetworks(listOf(hub, network("ethereum", selected = true)))

        assertTrue(selection.items.first { it.chainId == "ethereum" }.selected)
        assertEquals(setOf("hydra"), selection.changes.added)
        assertTrue(selection.changes.removed.isEmpty())

        selection.updateNetworks(listOf(hub, hydra, network("ethereum", selected = true)))
        assertTrue(selection.items.first { it.chainId == "hydra" }.selected)
        selection.toggle("hub")
        assertFalse(selection.items.first { it.chainId == "hub" }.selected)
        assertEquals(setOf("hub"), selection.changes.removed)
    }

    @Test
    fun `several new ticks are separate from active ticks`() {
        val selection = SwapNetworkSelectionState(
            listOf(network("hub", selected = true), network("hydra", selected = false), network("ethereum", selected = false))
        )

        selection.toggle("hydra")
        selection.toggle("ethereum")

        assertEquals(setOf("hydra", "ethereum"), selection.changes.added)
        assertTrue(selection.changes.removed.isEmpty())
    }

    private fun network(chainId: String, selected: Boolean) = SwapNetworkFilter(
        chainId = chainId,
        title = chainId,
        icon = Icon.FromDrawableRes(0),
        selected = selected
    )
}
