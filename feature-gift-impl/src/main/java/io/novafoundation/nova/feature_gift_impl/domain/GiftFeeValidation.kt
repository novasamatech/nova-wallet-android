package io.novafoundation.nova.feature_gift_impl.domain

import io.novafoundation.nova.common.validation.Validation
import io.novafoundation.nova.common.validation.ValidationStatus
import io.novafoundation.nova.common.validation.ValidationSystem
import io.novafoundation.nova.common.validation.isTrueOrError
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.feature_wallet_api.domain.validation.sufficientBalanceGeneric
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.math.BigInteger

private class GiftFeeValidation(
    private val required: EvmFee
) : Validation<WeightedAssetTransfer, GiftSubmission.Reason> {

    override suspend fun validate(value: WeightedAssetTransfer): ValidationStatus<GiftSubmission.Reason> {
        val reviewed = value.fee.submissionFee as EvmFee
        return reviewed.covers(required) isTrueOrError { GiftSubmission.Reason.FEE_CHANGED }
    }
}

internal suspend fun WeightedAssetTransfer.validateGiftSubmission(
    required: EvmFee,
    transferable: BigInteger
): ValidationStatus<GiftSubmission.Reason> {
    val asset = originChainAsset
    val system = ValidationSystem<WeightedAssetTransfer, GiftSubmission.Reason> {
        validate(GiftFeeValidation(required))
        if (asset.type == Chain.Asset.Type.EvmNative) {
            sufficientBalanceGeneric(
                available = { asset.amountFromPlanks(transferable) },
                amount = { it.amount },
                fee = { asset.amountFromPlanks(it.fee.submissionFee.amount) },
                error = { GiftSubmission.Reason.BALANCE_CHANGED }
            )
        }
    }

    return system.validate(this).getOrThrow()
}
