package io.novafoundation.nova.feature_swap_impl.presentation.main

import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.analytics.FeatureId
import io.novafoundation.nova.analytics.FeatureOpenedTracker
import io.novafoundation.nova.analytics.SwapSource
import io.novafoundation.nova.analytics.SwapStage
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapEntryPoint
import io.novafoundation.nova.feature_swap_impl.presentation.common.analytics.toAnalyticsSource

/**
 * Reports the user's visits to the swap form. It sends `swap_screen_opened` when a visit starts and reports the
 * entry to [FeatureOpenedTracker], which sends `feature_opened {swap}` only when the section changes. A visit that
 * ends without Continue sends `swap_abandoned {setup}`.
 *
 * Visits follow what the user sees, not the ViewModel lifetime: the Swaps tab keeps one ViewModel for the
 * whole session, so its `init` and `onCleared` no longer mark an entry and an exit.
 */
class SwapFormVisitTracker(
    private val analyticsService: AnalyticsService,
    private val featureOpenedTracker: FeatureOpenedTracker
) {

    /** Source of the visit in progress, null while the user is not on the form. */
    private var visitSource: SwapSource? = null

    private var proceededToConfirmation = false

    /** A standalone form is a pushed screen living exactly one visit; the tab reports its visits from the fragment. */
    fun onFormCreated(display: SwapFormDisplay, entryPoint: SwapEntryPoint) {
        if (display == SwapFormDisplay.STANDALONE) {
            startVisit(entryPoint.toAnalyticsSource())
        }
    }

    /** Navigation opened the form with a payload, or Retry refilled it: a new entry even during a visit. */
    fun onEntry(entryPoint: SwapEntryPoint) {
        startVisit(entryPoint.toAnalyticsSource())
    }

    /**
     * The tab form is displayed. Without a visit in progress the bottom bar opened it; with one, the user came
     * back from a screen opened over the form or the screen was recreated. Such a return continues the visit, but
     * it is an entry to swap again when the screen opened over the form belonged to another section (Get asset
     * opens Receive, Buy or the DApp browser): [FeatureOpenedTracker] sends `feature_opened {swap}` only then.
     */
    fun onTabShown() {
        if (visitSource == null) {
            startVisit(SwapSource.SWAPS_TAB)
        } else {
            featureOpenedTracker.onFeatureOpened(FeatureId.SWAP)
        }
    }

    /** The tab form stopped being displayed; only a switch to another tab leaves it. */
    fun onTabHidden(tabStillSelected: Boolean) {
        if (!tabStillSelected) {
            endVisit()
        }
    }

    /** After a completed swap the tab form is ready for the next one, which is a new visit from the tab. */
    fun onSwapCompleted() {
        startVisit(SwapSource.SWAPS_TAB)
    }

    /**
     * Continue passed the checks. Returns the source to attribute `swap_initiated` to, or null when the visit
     * already ended: its abandonment is sent and stays as it is.
     */
    fun onProceededToConfirmation(): SwapSource? {
        val source = visitSource ?: return null
        proceededToConfirmation = true

        return source
    }

    fun onFormCleared() {
        endVisit()
    }

    private fun startVisit(source: SwapSource) {
        endVisit()

        visitSource = source
        proceededToConfirmation = false

        analyticsService.track(AnalyticsEvent.SwapScreenOpened(source))
        featureOpenedTracker.onFeatureOpened(FeatureId.SWAP)
    }

    /** Leaving the form without Continue abandons the setup stage. */
    private fun endVisit() {
        if (visitSource == null) return
        visitSource = null

        if (!proceededToConfirmation) {
            analyticsService.track(AnalyticsEvent.SwapAbandoned(SwapStage.SETUP))
        }
    }
}
