package io.novafoundation.nova.analytics

import io.novafoundation.nova.test_shared.RecordingAnalyticsService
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

    @Test
    fun `leaving the current feature lets its next entry be reported`() {
        tracker.onFeatureOpened(FeatureId.SWAP)

        tracker.onFeatureLeft(FeatureId.SWAP)
        tracker.onFeatureOpened(FeatureId.SWAP)

        assertEquals(listOf("swap", "swap"), reportedFeatures())
    }

    @Test
    fun `leaving another feature keeps the current one`() {
        tracker.onFeatureOpened(FeatureId.STAKING)

        tracker.onFeatureLeft(FeatureId.SWAP)
        tracker.onFeatureOpened(FeatureId.STAKING)

        assertEquals(listOf("staking"), reportedFeatures())
    }

    @Test
    fun `leaving a feature sends nothing`() {
        tracker.onFeatureOpened(FeatureId.SWAP)

        tracker.onFeatureLeft(FeatureId.SWAP)

        assertEquals(listOf("swap"), reportedFeatures())
    }

    private fun reportedFeatures(): List<Any?> {
        return analyticsService.events.map { event ->
            assertEquals("feature_opened", event.name)
            event.properties["feature_id"]
        }
    }
}
