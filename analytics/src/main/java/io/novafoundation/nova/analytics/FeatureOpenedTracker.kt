package io.novafoundation.nova.analytics

/**
 * Reports `feature_opened` once per section change, whoever detects the entry: navigation
 * hosts in the app module and sections that track their own visits, such as the swap form
 * in the Swaps tab. Repeated entries to the current section are collapsed: the event answers
 * "did they get to staking", not "how often did they come back".
 */
interface FeatureOpenedTracker {

    fun onFeatureOpened(feature: FeatureId)
}

class RealFeatureOpenedTracker(
    private val analyticsService: AnalyticsService
) : FeatureOpenedTracker {

    private var currentFeature: FeatureId? = null

    @Synchronized
    override fun onFeatureOpened(feature: FeatureId) {
        if (feature == currentFeature) return

        currentFeature = feature
        analyticsService.track(AnalyticsEvent.FeatureOpened(feature))
    }
}
