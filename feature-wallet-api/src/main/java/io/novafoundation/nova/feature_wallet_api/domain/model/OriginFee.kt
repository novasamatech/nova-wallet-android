package io.novafoundation.nova.feature_wallet_api.domain.model

import io.novafoundation.nova.feature_account_api.data.model.Fee
import io.novafoundation.nova.feature_account_api.data.model.FeeBase
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.runtime.ext.fullId

data class OriginFee(
    val submissionFee: SubmissionFee,
    val deliveryFee: SubmissionFee?,
) {

    val totalInSubmissionAsset: FeeBase = createTotalFeeInSubmissionAsset()

    fun replaceSubmissionFee(submissionFee: SubmissionFee): OriginFee {
        return copy(submissionFee = submissionFee)
    }

    private fun createTotalFeeInSubmissionAsset(): FeeBase {
        if (deliveryFee == null || deliveryFee.asset.fullId != submissionFee.asset.fullId) return submissionFee

        return object : FeeBase {
            override val asset = submissionFee.asset

            override val amount = submissionFee.amount + deliveryFee.amount

            override val displayAmount = submissionFee.displayAmount + deliveryFee.displayAmount
        }
    }
}

fun OriginFee.intoFeeList(): List<Fee> {
    return listOfNotNull(submissionFee, deliveryFee)
}
