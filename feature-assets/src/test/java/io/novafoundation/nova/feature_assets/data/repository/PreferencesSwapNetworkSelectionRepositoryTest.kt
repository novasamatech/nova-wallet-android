package io.novafoundation.nova.feature_assets.data.repository

import io.novafoundation.nova.common.data.storage.Preferences
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.whenever
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

class PreferencesSwapNetworkSelectionRepositoryTest {

    private val preferences = mock(Preferences::class.java)

    private val repository = PreferencesSwapNetworkSelectionRepository(preferences)

    @Test
    fun `updates preserve saved networks absent from the available catalogue`() {
        whenever(preferences.getStringSet(any())).thenReturn(setOf("hub", "hydra-offline", "kusama"))

        repository.updateNetworks(added = setOf("ethereum"), removed = setOf("kusama"))

        verify(preferences).putStringSet("SWAP_TOKEN_SELECTION_SAVED_NETWORKS", setOf("hub", "hydra-offline", "ethereum"))
    }

    @Test
    fun `successive sheet edits merge with the latest saved preferences`() {
        var saved = setOf("hub", "hydra-offline")
        whenever(preferences.getStringSet(any())).thenAnswer { saved }
        doAnswer {
            saved = it.getArgument(1)
            null
        }.`when`(preferences).putStringSet(any(), any())

        repository.updateNetworks(added = setOf("ethereum"), removed = emptySet())
        repository.updateNetworks(added = setOf("kusama"), removed = setOf("hub"))

        assertEquals(setOf("hydra-offline", "ethereum", "kusama"), saved)
    }
}
