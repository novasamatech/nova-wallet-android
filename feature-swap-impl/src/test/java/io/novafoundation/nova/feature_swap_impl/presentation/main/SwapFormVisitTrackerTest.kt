package io.novafoundation.nova.feature_swap_impl.presentation.main

import io.novafoundation.nova.analytics.FeatureId
import io.novafoundation.nova.analytics.RealFeatureOpenedTracker
import io.novafoundation.nova.analytics.SwapSource
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapEntryPoint
import io.novafoundation.nova.test_shared.RecordingAnalyticsService
import io.novafoundation.nova.test_shared.SentEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SwapFormVisitTrackerTest {

    private val analyticsService = RecordingAnalyticsService()

    private val featureOpenedTracker = RealFeatureOpenedTracker(analyticsService)

    private val tracker = SwapFormVisitTracker(analyticsService, featureOpenedTracker)

    @Test
    fun `standalone form opens a visit from its payload when created`() {
        tracker.onFormCreated(SwapFormDisplay.STANDALONE, SwapEntryPoint.ASSET_DETAILS)

        assertEvents(screenOpened("asset_details"), swapFeatureOpened())
        assertEquals(SwapSource.ASSET_DETAILS, tracker.onProceededToConfirmation())
    }

    @Test
    fun `tab form sends nothing when created`() {
        tracker.onFormCreated(SwapFormDisplay.TAB, SwapEntryPoint.MAIN_SCREEN)

        assertEvents()
        assertNull(tracker.onProceededToConfirmation())
    }

    @Test
    fun `bottom bar entry opens the form from the swaps tab`() {
        tracker.onTabShown()

        assertEvents(screenOpened("swaps_tab"), swapFeatureOpened())
        assertEquals(SwapSource.SWAPS_TAB, tracker.onProceededToConfirmation())
    }

    @Test
    fun `navigation entry opens the form from its payload source`() {
        tracker.onEntry(SwapEntryPoint.OPERATION_DETAILS)
        tracker.onTabShown()

        assertEvents(screenOpened("operation_details"), swapFeatureOpened())
        assertEquals(SwapSource.OPERATION_DETAILS, tracker.onProceededToConfirmation())
    }

    @Test
    fun `hiding the form while the tab stays selected keeps the visit`() {
        tracker.onTabShown()

        tracker.onTabHidden(tabStillSelected = true)
        tracker.onTabShown()

        assertEvents(screenOpened("swaps_tab"), swapFeatureOpened())
    }

    @Test
    fun `returning to the form from another section opened over it reports swap again`() {
        tracker.onTabShown()
        // Get asset opens Receive over the form; Receive reports its own entry.
        tracker.onTabHidden(tabStillSelected = true)
        featureOpenedTracker.onFeatureOpened(FeatureId.RECEIVE)

        tracker.onTabShown()

        assertEvents(screenOpened("swaps_tab"), swapFeatureOpened(), featureOpened("receive"), swapFeatureOpened())
    }

    @Test
    fun `returning to the form while swap is still the current feature sends nothing and keeps the visit`() {
        tracker.onEntry(SwapEntryPoint.ASSET_DETAILS)
        tracker.onTabShown()

        // Token selection or settings opened over the form, or the screen was recreated.
        tracker.onTabHidden(tabStillSelected = true)
        tracker.onTabShown()

        assertEvents(screenOpened("asset_details"), swapFeatureOpened())
        assertEquals(SwapSource.ASSET_DETAILS, tracker.onProceededToConfirmation())
    }

    @Test
    fun `switching to another tab without continue abandons the setup`() {
        tracker.onTabShown()

        tracker.onTabHidden(tabStillSelected = false)

        assertEvents(screenOpened("swaps_tab"), swapFeatureOpened(), setupAbandoned())
    }

    @Test
    fun `continue that finishes after leaving the tab is not attributed and keeps the abandonment`() {
        tracker.onTabShown()
        tracker.onTabHidden(tabStillSelected = false)

        val source = tracker.onProceededToConfirmation()
        tracker.onFormCleared()

        assertNull(source)
        assertEvents(screenOpened("swaps_tab"), swapFeatureOpened(), setupAbandoned())
    }

    @Test
    fun `every return to the tab after leaving it is a new entry`() {
        tracker.onTabShown()
        tracker.onTabHidden(tabStillSelected = false)

        tracker.onTabShown()

        assertEvents(screenOpened("swaps_tab"), swapFeatureOpened(), setupAbandoned(), screenOpened("swaps_tab"))
    }

    @Test
    fun `feature opened is sent again after leaving for another section tab`() {
        tracker.onTabShown()
        // What MainViewModel does when the bottom bar switches to the Vote tab.
        tracker.onTabHidden(tabStillSelected = false)
        featureOpenedTracker.onFeatureLeft(FeatureId.SWAP)

        tracker.onTabShown()

        assertEvents(
            screenOpened("swaps_tab"),
            swapFeatureOpened(),
            setupAbandoned(),
            screenOpened("swaps_tab"),
            swapFeatureOpened()
        )
    }

    @Test
    fun `leaving the form after continue is not an abandonment`() {
        tracker.onTabShown()
        tracker.onProceededToConfirmation()

        tracker.onTabHidden(tabStillSelected = false)

        assertEvents(screenOpened("swaps_tab"), swapFeatureOpened())
    }

    @Test
    fun `continue in an earlier visit does not cover the next one`() {
        tracker.onTabShown()
        tracker.onProceededToConfirmation()
        tracker.onTabHidden(tabStillSelected = false)

        tracker.onTabShown()
        tracker.onTabHidden(tabStillSelected = false)

        assertEvents(screenOpened("swaps_tab"), swapFeatureOpened(), screenOpened("swaps_tab"), setupAbandoned())
    }

    @Test
    fun `retry after continue opens a new visit without an abandonment`() {
        tracker.onTabShown()
        tracker.onProceededToConfirmation()

        tracker.onEntry(SwapEntryPoint.RETRY)

        assertEvents(screenOpened("swaps_tab"), swapFeatureOpened(), screenOpened("retry"))
        assertEquals(SwapSource.RETRY, tracker.onProceededToConfirmation())
    }

    @Test
    fun `completed swap starts a new visit from the tab`() {
        tracker.onEntry(SwapEntryPoint.ASSET_DETAILS)
        tracker.onProceededToConfirmation()

        tracker.onSwapCompleted()
        tracker.onTabShown()

        assertEvents(screenOpened("asset_details"), swapFeatureOpened(), screenOpened("swaps_tab"))
        assertEquals(SwapSource.SWAPS_TAB, tracker.onProceededToConfirmation())
    }

    @Test
    fun `leaving after a completed swap without continue abandons the new visit`() {
        tracker.onTabShown()
        tracker.onProceededToConfirmation()
        tracker.onSwapCompleted()

        tracker.onTabHidden(tabStillSelected = false)

        assertEvents(screenOpened("swaps_tab"), swapFeatureOpened(), screenOpened("swaps_tab"), setupAbandoned())
    }

    @Test
    fun `new entry during a visit without continue abandons the previous one`() {
        tracker.onTabShown()

        tracker.onEntry(SwapEntryPoint.ASSET_DETAILS)

        assertEvents(screenOpened("swaps_tab"), swapFeatureOpened(), setupAbandoned(), screenOpened("asset_details"))
    }

    @Test
    fun `a visit is abandoned once even when its end is reported twice`() {
        tracker.onTabShown()

        tracker.onTabHidden(tabStillSelected = false)
        tracker.onFormCleared()

        assertEvents(screenOpened("swaps_tab"), swapFeatureOpened(), setupAbandoned())
    }

    @Test
    fun `clearing the form without a visit sends nothing`() {
        tracker.onFormCleared()

        assertEvents()
    }

    private fun assertEvents(vararg expected: SentEvent) {
        assertEquals(expected.toList(), analyticsService.sentEvents)
    }

    private fun screenOpened(source: String) = SentEvent("swap_screen_opened", mapOf("source" to source))

    private fun swapFeatureOpened() = featureOpened("swap")

    private fun featureOpened(featureId: String) = SentEvent("feature_opened", mapOf("feature_id" to featureId))

    private fun setupAbandoned() = SentEvent("swap_abandoned", mapOf("stage" to "setup"))
}
