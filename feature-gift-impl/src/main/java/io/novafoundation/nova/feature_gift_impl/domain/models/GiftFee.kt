package io.novafoundation.nova.feature_gift_impl.domain.models

import io.novafoundation.nova.common.utils.Fraction.Companion.percents
import io.novafoundation.nova.common.utils.orZero
import io.novafoundation.nova.common.utils.times
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.data.model.FeeBase
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_account_api.data.model.getAmount
import io.novafoundation.nova.feature_account_api.presenatation.mixin.addressInput.maxAction.MaxAvailableDeduction
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.math.BigInteger

// The Ethereum base fee grows by at most 12.5% per block. This covers two such blocks and stays below the funded claim fee.
private val GIFT_SPEND_QUOTE_RATE = 130.percents

data class GiftFee(
    val createGiftFee: SubmissionFee,
    val claimGiftFee: FeeBase,
    val fundingRecipient: String
) : FeeBase, MaxAvailableDeduction {

    fun replaceSubmission(newSubmissionFee: SubmissionFee): GiftFee {
        return copy(createGiftFee = newSubmissionFee)
    }

    override fun maxAmountDeductionFor(amountAsset: Chain.Asset): BigInteger {
        val createFeeAmount = createGiftFee.getAmount(amountAsset).orZero()
        val claimFeeAmount = claimGiftFee.getAmount(amountAsset).orZero()

        return createFeeAmount + claimFeeAmount
    }

    override val amount: BigInteger = createGiftFee.amount + claimGiftFee.amount

    override val displayAmount: BigInteger = createGiftFee.displayAmount + claimGiftFee.amount

    override val asset: Chain.Asset = createGiftFee.asset
}

internal fun SubmissionFee.withGiftClaimBuffer(): FeeBase {
    if (this !is EvmFee) return this

    // The recipient will claim at a later fee quote.
    val fundingAmount = displayAmount * 2.toBigInteger()

    return object : FeeBase {
        override val amount = fundingAmount

        override val asset = this@withGiftClaimBuffer.asset
    }
}

internal fun SubmissionFee.forGiftSpend(asset: Chain.Asset): SubmissionFee {
    if (this !is EvmFee || asset.type != Chain.Asset.Type.EvmNative || gasPricing is GasPricing.Legacy) return this

    // A native sweep reserves exactly the quoted price per gas, so a lower base fee cannot leave a refund on the gift account.
    return copy(gasPricing = GasPricing.Legacy(gasPricing.expectedFeePerGas))
}

/** The gas price can rise between showing the claim and signing it. The sweep pays exactly the price that was shown. */
internal fun SubmissionFee.forGiftSpendQuote(asset: Chain.Asset): SubmissionFee {
    val fee = forGiftSpend(asset)
    if (fee !is EvmFee || asset.type != Chain.Asset.Type.EvmNative) return fee

    val gasPrice = fee.gasPricing.maxFeePerGas * GIFT_SPEND_QUOTE_RATE.inFraction
    return fee.copy(gasPricing = GasPricing.Legacy(gasPrice))
}
