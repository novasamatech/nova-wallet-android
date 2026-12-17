package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.common.utils.formatting.toStripTrailingZerosString
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAAmountConstraints
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetWithAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.decimalAmount

internal fun formatExchangerARequestAmount(amount: ChainAssetWithAmount, amountConstraints: ExchangerAAmountConstraints): String {
    val decimalAmount = amount.decimalAmount
    amountConstraints.requireValid(amount.chainAsset, decimalAmount)
    return decimalAmount.toStripTrailingZerosString()
}
