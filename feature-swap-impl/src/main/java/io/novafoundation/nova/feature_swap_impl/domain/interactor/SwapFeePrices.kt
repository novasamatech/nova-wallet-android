package io.novafoundation.nova.feature_swap_impl.domain.interactor

import io.novafoundation.nova.feature_wallet_api.domain.model.FiatAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.Token
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId

internal class SwapFeePrices(
    val tokens: Map<FullChainAssetId, Token>,
    val segments: List<FiatAmount?>,
) {

    val total: FiatAmount?
        get() {
            val currency = segments.firstOrNull()?.currency ?: return null
            val total = segments.sumOf { amount ->
                if (amount == null || amount.currency != currency) return null

                amount.price
            }
            return FiatAmount(currency = currency, price = total)
        }
}
