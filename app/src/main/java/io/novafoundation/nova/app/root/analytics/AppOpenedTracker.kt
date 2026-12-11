package io.novafoundation.nova.app.root.analytics

import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.analytics.AssetListStyle
import io.novafoundation.nova.common.data.model.AssetViewMode
import io.novafoundation.nova.common.data.repository.AssetsViewModeRepository
import javax.inject.Inject

/**
 * Reports `app_opened` with the Assets screen view saved on the device at that moment,
 * so the Tokens / Networks choice is visible without a dedicated event.
 */
class AppOpenedTracker @Inject constructor(
    private val assetsViewModeRepository: AssetsViewModeRepository,
    private val analyticsService: AnalyticsService
) {

    fun trackAppOpened() {
        val assetListStyle = assetsViewModeRepository.getAssetViewMode().toAnalyticsStyle()

        analyticsService.track(AnalyticsEvent.AppOpened(isFirstLaunch = false, assetListStyle = assetListStyle))
    }

    private fun AssetViewMode.toAnalyticsStyle(): AssetListStyle = when (this) {
        AssetViewMode.TOKENS -> AssetListStyle.TOKENS
        AssetViewMode.NETWORKS -> AssetListStyle.NETWORKS
    }
}
