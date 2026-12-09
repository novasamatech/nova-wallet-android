package io.novafoundation.nova.app.root.analytics

import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.common.data.model.AssetViewMode
import org.junit.Assert.assertEquals
import org.junit.Test

class AssetListStyleMapperTest {

    @Test
    fun `tokens view is reported as tokens`() {
        val event = AnalyticsEvent.AppOpened(isFirstLaunch = false, assetListStyle = AssetViewMode.TOKENS.toAnalyticsStyle())

        assertEquals("app_opened", event.name)
        assertEquals(mapOf("is_first_launch" to false, "asset_list_style" to "tokens"), event.properties)
    }

    @Test
    fun `networks view is reported as networks`() {
        val event = AnalyticsEvent.AppOpened(isFirstLaunch = false, assetListStyle = AssetViewMode.NETWORKS.toAnalyticsStyle())

        assertEquals("app_opened", event.name)
        assertEquals(mapOf("is_first_launch" to false, "asset_list_style" to "networks"), event.properties)
    }
}
