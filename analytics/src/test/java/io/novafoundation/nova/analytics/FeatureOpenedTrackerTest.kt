package io.novafoundation.nova.analytics

import org.junit.Assert.assertEquals
import org.junit.Test

class FeatureOpenedTrackerTest {

    private val analyticsService = RecordingAnalyticsService()

    private val tracker = RealFeatureOpenedTracker(analyticsService)

    @Test
    fun `first entry to a feature is reported`() {
        tracker.onFeatureOpened(FeatureId.SWAP)

        assertEquals(listOf("swap"), reportedFeatures())
    }

    @Test
    fun `repeated entries to the current feature are collapsed`() {
        tracker.onFeatureOpened(FeatureId.SWAP)
        tracker.onFeatureOpened(FeatureId.SWAP)

        assertEquals(listOf("swap"), reportedFeatures())
    }

    @Test
    fun `returning to a feature after another one is reported again`() {
        tracker.onFeatureOpened(FeatureId.STAKING)
        tracker.onFeatureOpened(FeatureId.SWAP)
        tracker.onFeatureOpened(FeatureId.STAKING)

        assertEquals(listOf("staking", "swap", "staking"), reportedFeatures())
    }

    private fun reportedFeatures(): List<Any?> {
        return analyticsService.events.map { event ->
            assertEquals("feature_opened", event.name)
            event.properties["feature_id"]
        }
    }

    private class RecordingAnalyticsService : AnalyticsService {

        override var isEnabled = true

        val events = mutableListOf<AnalyticsEvent>()

        override fun track(event: AnalyticsEvent) {
            events += event
        }

        override suspend fun flush(reason: AnalyticsFlushReason) = Unit
    }
}
