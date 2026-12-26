package io.novafoundation.nova.feature_gift_impl.presentation.common

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.validation.ValidationExecutor
import io.novafoundation.nova.feature_gift_impl.domain.GiftSubmission
import io.novafoundation.nova.feature_gift_impl.R
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentCurrency
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_gift_impl.domain.models.CreateGiftModel
import io.novafoundation.nova.feature_gift_impl.domain.models.GiftFee
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransfer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransferPayload
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.buildAssetTransfer
import io.novafoundation.nova.feature_wallet_api.domain.model.Asset
import io.novafoundation.nova.feature_wallet_api.domain.model.OriginFee
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.runtime.multiNetwork.ChainWithAsset
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.math.BigDecimal

fun ValidationExecutor.showGiftReview(review: GiftSubmission.ReviewRequired, resourceManager: ResourceManager) {
    presentError(review.failure) { reason ->
        val title = when (reason) {
            GiftSubmission.Reason.FEE_CHANGED -> R.string.gift_fee_changed_title
            GiftSubmission.Reason.BALANCE_CHANGED -> R.string.error_not_enough_to_pay_fee_title
        }
        resourceManager.getString(title) to resourceManager.getString(R.string.gift_fee_changed)
    }
}

fun buildGiftValidationPayload(
    createGiftModel: CreateGiftModel,
    asset: Asset,
    transferMax: Boolean,
    feePaymentCurrency: FeePaymentCurrency,
    fee: GiftFee,
): AssetTransferPayload {
    val transferAmount = createGiftModel.amount + createGiftModel.chainAsset.amountFromPlanks(fee.claimGiftFee.amount)

    val transfer = buildTransfer(
        metaAccount = createGiftModel.senderMetaAccount,
        chain = createGiftModel.chain,
        chainAsset = createGiftModel.chainAsset,
        amount = transferAmount,
        transferringMaxAmount = transferMax,
        feePaymentCurrency = feePaymentCurrency,
        address = fee.fundingRecipient,
    )

    val originFee = OriginFee(
        submissionFee = fee.createGiftFee,
        deliveryFee = null
    )

    return AssetTransferPayload(
        transfer = WeightedAssetTransfer(
            assetTransfer = transfer,
            fee = originFee
        ),
        crossChainFee = null,
        originFee = originFee,
        originCommissionAsset = asset,
        originUsedAsset = asset
    )
}

private fun buildTransfer(
    metaAccount: MetaAccount,
    chain: Chain,
    chainAsset: Chain.Asset,
    feePaymentCurrency: FeePaymentCurrency,
    amount: BigDecimal,
    transferringMaxAmount: Boolean,
    address: String,
): AssetTransfer {
    val chainWithAsset = ChainWithAsset(chain, chainAsset)
    return buildAssetTransfer(
        metaAccount = metaAccount,
        feePaymentCurrency = feePaymentCurrency,
        origin = chainWithAsset,
        destination = chainWithAsset,
        amount = amount,
        transferringMaxAmount = transferringMaxAmount,
        address = address
    )
}
