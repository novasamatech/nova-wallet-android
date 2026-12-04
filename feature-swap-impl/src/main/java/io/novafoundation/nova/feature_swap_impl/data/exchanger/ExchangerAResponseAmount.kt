package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.common.utils.isNegative
import io.novafoundation.nova.common.utils.isZero
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.io.IOException

internal fun parseExchangerAAmount(raw: String?, asset: Chain.Asset, field: String, allowZero: Boolean): Balance {
    val amount = raw?.toBigDecimalOrNull()
    if (amount == null || amount.isNegative || (!allowZero && amount.isZero)) {
        throw IOException("Invalid Exchanger A amount field: $field")
    }

    return try {
        amount.scaleByPowerOfTen(asset.precision.value).toBigIntegerExact()
    } catch (error: ArithmeticException) {
        throw IOException("Invalid Exchanger A amount field: $field", error)
    }
}
