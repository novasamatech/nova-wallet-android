package io.novafoundation.nova.feature_swap_impl.presentation.main

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.images.Icon
import io.novafoundation.nova.feature_account_api.presenatation.chain.ChainUi
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.openSwapHistoryDetailsIfWalletSelected
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetView
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetsView
import io.novafoundation.nova.test_shared.whenever
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

class SwapContinuationBannerTest {

    private val id = SwapHistoryItemId(metaAccountId = 7, swapId = "saved")

    private val resourceManager = mock(ResourceManager::class.java)

    @Test
    fun `banner shows formatted amounts and destination icons`() {
        val input = SwapAssetView.Model(
            assetIcon = Icon.FromLink("dot"),
            amount = AmountModel(token = "2 DOT", fiat = null),
        )
        val output = SwapAssetView.Model(
            assetIcon = Icon.FromLink("eth"),
            amount = AmountModel(token = "≈ 0.001 ETH", fiat = null),
            chainUi = ChainUi(id = "ethereum", name = "Ethereum", icon = "chain"),
        )
        val assets = SwapAssetsView.Model(assetIn = input, assetOut = output)
        whenever(resourceManager.getString(R.string.swap_history_pair, "2 DOT", "≈ 0.001 ETH")).thenReturn("2 DOT → ≈ 0.001 ETH")

        val banner = mapSwapContinuationBanner(id, assets, resourceManager)

        assertEquals(id, banner.id)
        assertEquals(
            SwapContinuationBannerModel.Details(pair = "2 DOT → ≈ 0.001 ETH", tokenIcon = output.assetIcon, chainIcon = "chain"),
            banner.details,
        )
    }

    @Test
    fun `missing asset metadata keeps the banner available without details`() {
        val banner = mapSwapContinuationBanner(id, null, resourceManager)

        assertEquals(id, banner.id)
        assertNull(banner.details)
    }

    @Test
    fun `only the selected wallet opens details from the banner`() {
        val router = mock(SwapRouter::class.java)

        router.openSwapHistoryDetailsIfWalletSelected(id, selectedMetaAccountId = 8)
        verifyNoInteractions(router)

        router.openSwapHistoryDetailsIfWalletSelected(id, selectedMetaAccountId = 7)
        verify(router).openSwapHistoryDetails(id)
    }
}
