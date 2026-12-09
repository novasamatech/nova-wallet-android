package io.novafoundation.nova.app.root.analytics

import io.novafoundation.nova.analytics.AssetListStyle
import io.novafoundation.nova.common.data.model.AssetViewMode

fun AssetViewMode.toAnalyticsStyle(): AssetListStyle = when (this) {
    AssetViewMode.TOKENS -> AssetListStyle.TOKENS
    AssetViewMode.NETWORKS -> AssetListStyle.NETWORKS
}
