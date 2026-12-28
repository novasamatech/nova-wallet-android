package io.novafoundation.nova.app.root.analytics

import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.common.data.model.AssetViewMode
import io.novafoundation.nova.common.data.repository.AssetsViewModeRepository
import io.novafoundation.nova.test_shared.whenever
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.only
import org.mockito.Mockito.verify

class AppOpenedTrackerTest {

    private val assetsViewModeRepository = mock(AssetsViewModeRepository::class.java)

    private val analyticsService = mock(AnalyticsService::class.java)

    private val tracker = AppOpenedTracker(assetsViewModeRepository, analyticsService)

    @Test
    fun `tokens view is sent as tokens`() {
        whenever(assetsViewModeRepository.getAssetViewMode()).thenReturn(AssetViewMode.TOKENS)

        tracker.trackAppOpened()

        assertTrackedAppOpened(assetListStyle = "tokens")
    }

    @Test
    fun `networks view is sent as networks`() {
        whenever(assetsViewModeRepository.getAssetViewMode()).thenReturn(AssetViewMode.NETWORKS)

        tracker.trackAppOpened()

        assertTrackedAppOpened(assetListStyle = "networks")
    }

    private fun assertTrackedAppOpened(assetListStyle: String) {
        val eventCaptor = ArgumentCaptor.forClass(AnalyticsEvent::class.java)
        verify(analyticsService, only()).track(eventCaptor.capture() ?: AnalyticsEvent.SessionStarted)

        assertEquals("app_opened", eventCaptor.value.name)
        assertEquals(mapOf("is_first_launch" to false, "asset_list_style" to assetListStyle), eventCaptor.value.properties)
    }
}
