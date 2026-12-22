package io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee

import android.os.Parcelable
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.data.model.Fee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFee
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.util.ChainAssetParcel
import io.novasama.substrate_sdk_android.runtime.AccountId
import kotlinx.parcelize.Parcelize
import java.math.BigInteger

sealed interface FeeParcelModel : Parcelable {

    val amount: BigInteger

    val submissionOrigin: SubmissionOriginParcelModel

    val asset: ChainAssetParcel
}

@Parcelize
class SubmissionOriginParcelModel(
    val executingAccount: AccountId,
    val signingAccount: AccountId
) : Parcelable

@Parcelize
class EvmFeeParcelModel(
    val gasLimit: BigInteger,
    val gasPrice: BigInteger,
    override val amount: BigInteger,
    override val submissionOrigin: SubmissionOriginParcelModel,
    override val asset: ChainAssetParcel,
    val additionalFee: BigInteger = BigInteger.ZERO,
    val additionalFeeReserve: BigInteger = additionalFee
) : FeeParcelModel

@Parcelize
class Eip1559FeeParcelModel(
    val gasLimit: BigInteger,
    val maxPriorityFeePerGas: BigInteger,
    val maxFeePerGas: BigInteger,
    val expectedFeePerGas: BigInteger,
    override val submissionOrigin: SubmissionOriginParcelModel,
    override val asset: ChainAssetParcel,
    val additionalFee: BigInteger = BigInteger.ZERO,
    val additionalFeeReserve: BigInteger = additionalFee
) : FeeParcelModel {

    override val amount: BigInteger
        get() = gasLimit * maxFeePerGas + additionalFeeReserve
}

@Parcelize
class SimpleFeeParcelModel(
    override val amount: BigInteger,
    override val submissionOrigin: SubmissionOriginParcelModel,
    override val asset: ChainAssetParcel
) : FeeParcelModel

fun mapFeeToParcel(fee: Fee): FeeParcelModel {
    val submissionOrigin = mapSubmissionOriginToParcel(fee.submissionOrigin)
    val assetParcel = ChainAssetParcel(fee.asset)

    return when (fee) {
        is EvmFee -> when (val pricing = fee.gasPricing) {
            is GasPricing.Legacy -> EvmFeeParcelModel(
                gasLimit = fee.gasLimit,
                additionalFee = fee.additionalFee,
                additionalFeeReserve = fee.additionalFeeReserve,
                gasPrice = pricing.gasPrice,
                amount = fee.amount,
                submissionOrigin = submissionOrigin,
                asset = assetParcel
            )

            is GasPricing.Eip1559 -> Eip1559FeeParcelModel(
                gasLimit = fee.gasLimit,
                additionalFee = fee.additionalFee,
                additionalFeeReserve = fee.additionalFeeReserve,
                maxPriorityFeePerGas = pricing.maxPriorityFeePerGas,
                maxFeePerGas = pricing.maxFeePerGas,
                expectedFeePerGas = pricing.expectedFeePerGas,
                submissionOrigin = submissionOrigin,
                asset = assetParcel
            )
        }

        else -> SimpleFeeParcelModel(
            amount = fee.amount,
            submissionOrigin = submissionOrigin,
            asset = assetParcel
        )
    }
}

fun Fee.toParcel(): FeeParcelModel {
    return mapFeeToParcel(this)
}

fun FeeParcelModel.toDomain(): Fee {
    return mapFeeFromParcel(this)
}

private fun mapSubmissionOriginToParcel(submissionOrigin: SubmissionOrigin): SubmissionOriginParcelModel {
    return with(submissionOrigin) { SubmissionOriginParcelModel(executingAccount = executingAccount, signingAccount = signingAccount) }
}

fun mapFeeFromParcel(parcelFee: FeeParcelModel): Fee {
    val submissionOrigin = mapSubmissionOriginFromParcel(parcelFee.submissionOrigin)

    return when (parcelFee) {
        is EvmFeeParcelModel -> EvmFee(
            gasLimit = parcelFee.gasLimit,
            additionalFee = parcelFee.additionalFee,
            additionalFeeReserve = parcelFee.additionalFeeReserve,
            gasPricing = GasPricing.Legacy(parcelFee.gasPrice),
            submissionOrigin = submissionOrigin,
            asset = parcelFee.asset.value
        )

        is Eip1559FeeParcelModel -> EvmFee(
            gasLimit = parcelFee.gasLimit,
            additionalFee = parcelFee.additionalFee,
            additionalFeeReserve = parcelFee.additionalFeeReserve,
            gasPricing = GasPricing.Eip1559(parcelFee.maxPriorityFeePerGas, parcelFee.maxFeePerGas, parcelFee.expectedFeePerGas),
            submissionOrigin = submissionOrigin,
            asset = parcelFee.asset.value
        )

        is SimpleFeeParcelModel -> SubstrateFee(parcelFee.amount, submissionOrigin, parcelFee.asset.value)
    }
}

private fun mapSubmissionOriginFromParcel(submissionOrigin: SubmissionOriginParcelModel): SubmissionOrigin {
    return with(submissionOrigin) { SubmissionOrigin(executingAccount = executingAccount, signingAccount = signingAccount) }
}
