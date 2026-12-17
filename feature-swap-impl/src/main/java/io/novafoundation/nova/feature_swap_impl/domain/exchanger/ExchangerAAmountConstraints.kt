package io.novafoundation.nova.feature_swap_impl.domain.exchanger

import io.novafoundation.nova.common.view.input.DecimalInputConstraints
import io.novafoundation.nova.common.utils.integerDigits
import io.novafoundation.nova.common.utils.isNonNegative
import io.novafoundation.nova.common.utils.isPositive
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import java.math.BigDecimal

/** Amount limits shared by Exchanger A inputs, quotes and order creation. */
class ExchangerAAmountConstraints {

    private val limits = DecimalInputConstraints.Bounded(maxFractionDigits = 8, maxIntegerDigits = 15)

    fun forAsset(asset: Chain.Asset): DecimalInputConstraints.Bounded = limits.copy(
        maxFractionDigits = minOf(limits.maxFractionDigits, asset.precision.value)
    )

    fun roundDepositDown(asset: Chain.Asset, amount: Balance): Balance {
        require(amount.isNonNegative)
        val unit = Balance.TEN.pow(asset.precision.value - forAsset(asset).maxFractionDigits)
        return amount - amount.mod(unit)
    }

    fun requireValid(asset: Chain.Asset, amount: BigDecimal) {
        require(amount.isPositive) { "Exchanger A amount must be positive" }
        val limits = forAsset(asset)
        if (amount.stripTrailingZeros().scale() > limits.maxFractionDigits || amount.integerDigits > limits.maxIntegerDigits) {
            throw ExchangerAAmountPrecisionExceeded(limits)
        }
    }
}

class ExchangerAAmountPrecisionExceeded(val constraints: DecimalInputConstraints.Bounded) :
    IllegalArgumentException("Amount exceeds Exchanger A digit limits")
