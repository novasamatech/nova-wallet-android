package io.novafoundation.nova.app.root.analytics

import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.analytics.FeatureId
import io.novafoundation.nova.analytics.FeatureOpenedTracker
import io.novafoundation.nova.app.R
import io.novafoundation.nova.common.di.scope.FeatureScope
import javax.inject.Inject

/**
 * Reports which product section the user opened, wherever they opened it from.
 *
 * Destinations arrive from more than one navigation host — the root graph and the
 * split screen both launch major sections — so the mapping lives here once instead of
 * in each host. The de-duplication is shared through [FeatureOpenedTracker]: repeated
 * entries to the current section are collapsed, whoever reports them.
 *
 * Swap is not mapped here: the swap form, in its tab or as a standalone screen, reports its
 * own entries to the same [FeatureOpenedTracker] through SwapFormVisitTracker, so the visit
 * and the feature entry have one owner.
 */
@FeatureScope
class FeatureNavigationTracker @Inject constructor(
    private val analyticsService: AnalyticsService,
    private val featureOpenedTracker: FeatureOpenedTracker
) {

    fun onDestinationChanged(destinationId: Int) {
        if (destinationId == R.id.novaCardFragment) {
            analyticsService.track(AnalyticsEvent.NovaCardOpened)
        }

        // Screens outside any tracked section leave the current one in place, so
        // returning to it from a detail screen does not re-report it.
        val feature = featureFor(destinationId) ?: return

        featureOpenedTracker.onFeatureOpened(feature)
    }

    private fun featureFor(destinationId: Int): FeatureId? = when (destinationId) {
        R.id.stakingDashboardFragment, R.id.stakingFragment, R.id.startStakingLandingFragment -> FeatureId.STAKING
        R.id.voteFragment, R.id.referendumDetailsFragment, R.id.delegateListFragment -> FeatureId.GOVERNANCE
        R.id.userContributionsFragment, R.id.crowdloanContributeFragment -> FeatureId.CROWDLOANS
        R.id.dAppsFragment, R.id.dappBrowserFragment, R.id.dappSearchFragment, R.id.dappTabsFragment -> FeatureId.DAPPS
        R.id.nftListFragment -> FeatureId.NFT
        R.id.buyFlowFragment, R.id.buyFlowNetworkFragment -> FeatureId.BUY
        R.id.sendFlowFragment, R.id.sendFlowNetworkFragment -> FeatureId.SEND
        R.id.receiveFlowFragment, R.id.receiveFlowNetworkFragment, R.id.receiveFragment -> FeatureId.RECEIVE
        R.id.profileFragment -> FeatureId.SETTINGS
        else -> null
    }
}
