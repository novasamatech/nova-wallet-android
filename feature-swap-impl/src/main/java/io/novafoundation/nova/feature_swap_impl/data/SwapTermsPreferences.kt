package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.common.data.storage.Preferences
import javax.inject.Inject

class SwapTermsPreferences @Inject constructor(private val preferences: Preferences) {

    fun isAccepted(exchangeType: SwapExchangeType): Boolean = preferences.getBoolean(acceptanceKey(exchangeType), defaultValue = false)

    fun markAccepted(exchangeType: SwapExchangeType) = preferences.putBoolean(acceptanceKey(exchangeType), true)

    private fun acceptanceKey(exchangeType: SwapExchangeType): String {
        val key = when (exchangeType) {
            SwapExchangeType.HYDRATION -> "hydration"
            SwapExchangeType.ASSET_CONVERSION -> "asset-conversion"
            SwapExchangeType.CROSS_CHAIN -> "cross-chain"
            SwapExchangeType.EXCHANGER_A -> "exchanger-a"
        }
        return "swap.terms.accepted.$key"
    }
}
