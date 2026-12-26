package io.novafoundation.nova.feature_swap_impl.domain

import io.novafoundation.nova.common.utils.atLeastZero
import io.novafoundation.nova.feature_wallet_api.domain.model.Asset
import io.novafoundation.nova.common.view.input.DecimalInputConstraints
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.math.BigInteger

internal fun swapMaximum(transferable: BigInteger, countedTowardsEd: BigInteger, minimumBalance: BigInteger, fee: BigInteger): BigInteger {
    val alreadyRetained = (countedTowardsEd - transferable).atLeastZero()
    val additionalReserve = (minimumBalance - alreadyRetained).atLeastZero()
    return (transferable - additionalReserve - fee).atLeastZero()
}

internal fun BigInteger.swapMaxFeeMargin(): BigInteger = this / BigInteger.valueOf(100)

internal fun BigInteger.withSwapMaxFeeMargin(): BigInteger = this + swapMaxFeeMargin()

internal fun Asset.swapMaximum(minimumBalance: BigInteger, fee: BigInteger = BigInteger.ZERO): BigInteger {
    return swapMaximum(transferableInPlanks, balanceCountedTowardsEDInPlanks, minimumBalance, fee)
}

internal fun DecimalInputConstraints.roundMaxDown(amount: Balance, asset: Chain.Asset): Balance {
    val precision = asset.precision.value
    val fractionDigits = when (this) {
        DecimalInputConstraints.Unlimited -> return amount
        is DecimalInputConstraints.FractionOnly -> maxFractionDigits
        is DecimalInputConstraints.Bounded -> maxFractionDigits
    }
    val unit = Balance.TEN.pow((precision - fractionDigits).coerceAtLeast(0))
    val rounded = amount - amount.mod(unit)
    return when (this) {
        is DecimalInputConstraints.Bounded -> rounded.coerceAtMost(Balance.TEN.pow(precision + maxIntegerDigits) - unit)
        DecimalInputConstraints.Unlimited, is DecimalInputConstraints.FractionOnly -> rounded
    }
}
