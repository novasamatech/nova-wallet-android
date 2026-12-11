package io.novafoundation.nova.analytics

/**
 * Reports `feature_opened` once per section change, whoever detects the entry: navigation
 * hosts in the app module and sections that track their own visits, such as the swap form
 * in the Swaps tab. Repeated entries to the current section are collapsed: the event answers
 * "did they get to staking", not "how often did they come back".
 */
interface FeatureOpenedTracker {

    fun onFeatureOpened(feature: FeatureId)

    /**
     * The user left [feature] for a place no section reports, such as a bottom tab of a section that does not
     * track its entries yet. The next entry to [feature] is reported again. Sends nothing, and keeps the current
     * section when it is a different one.
     */
    fun onFeatureLeft(feature: FeatureId)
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

    @Synchronized
    override fun onFeatureLeft(feature: FeatureId) {
        if (feature == currentFeature) {
            currentFeature = null
        }
    }
}
