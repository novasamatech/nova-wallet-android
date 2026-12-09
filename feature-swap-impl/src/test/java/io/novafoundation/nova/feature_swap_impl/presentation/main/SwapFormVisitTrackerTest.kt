package io.novafoundation.nova.feature_swap_impl.presentation.main

import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.analytics.SwapSource
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.atLeast
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

class SwapFormVisitTrackerTest {

    private val analyticsService = mock(AnalyticsService::class.java)

    private val tracker = SwapFormVisitTracker(analyticsService, initialSource = SwapSource.MAIN_SCREEN)

    @Test
    fun `bottom bar entry opens the form from the swaps tab`() {
        tracker.startVisitIfNone(SwapSource.SWAPS_TAB)

        assertEquals(opened("swaps_tab"), trackedEvents())
        assertEquals(SwapSource.SWAPS_TAB, tracker.entrySource)
    }

    @Test
    fun `navigation entry opens the form from its own source`() {
        tracker.startVisit(SwapSource.ASSET_DETAILS)

        assertEquals(opened("asset_details"), trackedEvents())
        assertEquals(SwapSource.ASSET_DETAILS, tracker.entrySource)
    }

    @Test
    fun `returning to the form during a visit is not a new entry`() {
        tracker.startVisit(SwapSource.MAIN_SCREEN)

        tracker.startVisitIfNone(SwapSource.SWAPS_TAB)

        assertEquals(opened("main_screen"), trackedEvents())
        assertEquals(SwapSource.MAIN_SCREEN, tracker.entrySource)
    }

    @Test
    fun `every return to the tab after leaving it is a new entry`() {
        tracker.startVisitIfNone(SwapSource.SWAPS_TAB)
        tracker.endVisit()
        tracker.startVisitIfNone(SwapSource.SWAPS_TAB)

        assertEquals(opened("swaps_tab") + abandoned() + opened("swaps_tab"), trackedEvents())
    }

    @Test
    fun `leaving the form without continue abandons the setup`() {
        tracker.startVisitIfNone(SwapSource.SWAPS_TAB)

        tracker.endVisit()

        assertEquals(opened("swaps_tab") + abandoned(), trackedEvents())
    }

    @Test
    fun `leaving the form after continue is not an abandonment`() {
        tracker.startVisitIfNone(SwapSource.SWAPS_TAB)
        tracker.markProceededToConfirmation()

        tracker.endVisit()

        assertEquals(opened("swaps_tab"), trackedEvents())
    }

    @Test
    fun `continue in an earlier visit does not cover the next one`() {
        tracker.startVisitIfNone(SwapSource.SWAPS_TAB)
        tracker.markProceededToConfirmation()
        tracker.endVisit()

        tracker.startVisitIfNone(SwapSource.SWAPS_TAB)
        tracker.endVisit()

        assertEquals(opened("swaps_tab") + opened("swaps_tab") + abandoned(), trackedEvents())
    }

    @Test
    fun `retry after continue opens a new visit without an abandonment`() {
        tracker.startVisitIfNone(SwapSource.SWAPS_TAB)
        tracker.markProceededToConfirmation()

        tracker.startVisit(SwapSource.RETRY)

        assertEquals(opened("swaps_tab") + opened("retry"), trackedEvents())
        assertEquals(SwapSource.RETRY, tracker.entrySource)
    }

    @Test
    fun `new entry during a visit without continue abandons the previous one`() {
        tracker.startVisitIfNone(SwapSource.SWAPS_TAB)

        tracker.startVisit(SwapSource.OPERATION_DETAILS)

        assertEquals(opened("swaps_tab") + abandoned() + opened("operation_details"), trackedEvents())
    }

    @Test
    fun `a visit is abandoned once even when its end is reported twice`() {
        tracker.startVisitIfNone(SwapSource.SWAPS_TAB)

        tracker.endVisit()
        tracker.endVisit()

        assertEquals(opened("swaps_tab") + abandoned(), trackedEvents())
    }

    @Test
    fun `ending without a visit sends nothing`() {
        tracker.endVisit()

        assertEquals(emptyList<TrackedEvent>(), trackedEvents())
        assertEquals(SwapSource.MAIN_SCREEN, tracker.entrySource)
    }

    @Test
    fun `entry source outlives the visit for a late swap initiation`() {
        tracker.startVisit(SwapSource.ASSET_DETAILS)

        tracker.endVisit()

        assertEquals(SwapSource.ASSET_DETAILS, tracker.entrySource)
    }

    private fun opened(source: String) = listOf(
        TrackedEvent("swap_screen_opened", mapOf("source" to source)),
        TrackedEvent("feature_opened", mapOf("feature_id" to "swap"))
    )

    private fun abandoned() = listOf(TrackedEvent("swap_abandoned", mapOf("stage" to "setup")))

    private fun trackedEvents(): List<TrackedEvent> {
        val captor = ArgumentCaptor.forClass(AnalyticsEvent::class.java)
        verify(analyticsService, atLeast(0)).track(captor.capture() ?: AnalyticsEvent.SessionStarted)

        return captor.allValues.map { TrackedEvent(it.name, it.properties) }
    }

    private data class TrackedEvent(val name: String, val properties: Map<String, Any>)
}
