package io.novafoundation.nova.feature_swap_impl.presentation.main

import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.analytics.FeatureId
import io.novafoundation.nova.analytics.SwapSource
import io.novafoundation.nova.analytics.SwapStage

/**
 * Reports the user's visits to the swap form: `swap_screen_opened` and `feature_opened {swap}` when a visit
 * starts, `swap_abandoned {setup}` when it ends without Continue.
 *
 * Visits follow what the user sees, not the ViewModel lifetime: the Swaps tab keeps one ViewModel for the
 * whole session, so its `init` and `onCleared` no longer mark an entry and an exit.
 */
class SwapFormVisitTracker(
    private val analyticsService: AnalyticsService,
    initialSource: SwapSource
) {

    /** Where the latest entry to the form came from; `swap_initiated` is attributed to it. */
    var entrySource: SwapSource = initialSource
        private set

    private var visitInProgress = false

    private var proceededToConfirmation = false

    /** A new entry with its own source: ends the visit in progress, if any, and starts a new one. */
    fun startVisit(source: SwapSource) {
        endVisit()

        entrySource = source
        visitInProgress = true
        proceededToConfirmation = false

        analyticsService.track(AnalyticsEvent.SwapScreenOpened(source))
        analyticsService.track(AnalyticsEvent.FeatureOpened(FeatureId.SWAP))
    }

    /**
     * The form is shown without a new entry: the bottom bar selected the tab, the user came back from a screen
     * opened over the form, or the screen was recreated. Only the first of these starts a visit.
     */
    fun startVisitIfNone(source: SwapSource) {
        if (!visitInProgress) startVisit(source)
    }

    fun markProceededToConfirmation() {
        proceededToConfirmation = true
    }

    /** The user left the form; leaving it without Continue abandons the setup stage. */
    fun endVisit() {
        if (!visitInProgress) return
        visitInProgress = false

        if (!proceededToConfirmation) {
            analyticsService.track(AnalyticsEvent.SwapAbandoned(SwapStage.SETUP))
        }
    }
}
