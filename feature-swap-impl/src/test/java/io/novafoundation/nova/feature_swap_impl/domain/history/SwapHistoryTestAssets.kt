package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.common.utils.Precision
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.whenever
import org.mockito.Mockito.mock

fun createHistoryAsset(id: FullChainAssetId, symbol: String, precision: Int): SwapHistoryStep.Asset {
    val asset = mock(Chain.Asset::class.java)
    whenever(asset.chainId).thenReturn(id.chainId)
    whenever(asset.id).thenReturn(id.assetId)
    whenever(asset.symbol).thenReturn(TokenSymbol(symbol))
    whenever(asset.precision).thenReturn(Precision(precision))
    return SwapHistoryStep.Asset(id = id, chainAsset = asset)
}
