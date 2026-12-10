package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_account_api.data.model.FeeBase
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_swap_api.domain.model.fee.AtomicSwapOperationFee
import io.novafoundation.nova.runtime.ext.fullId
import io.novasama.substrate_sdk_android.extensions.toHexString

internal fun AtomicSwapOperationFee.historyFees(segmentIndex: Int): List<CreateSwapHistoryEntryParams.Fee> = buildList {
    add(submissionFee.historyFee(segmentIndex, CreateSwapHistoryEntryParams.Fee.Kind.SUBMISSION))
    addAll(postSubmissionFees.paidByAccount.map { it.historyFee(segmentIndex, CreateSwapHistoryEntryParams.Fee.Kind.PAID_BY_ACCOUNT) })
    addAll(postSubmissionFees.paidFromAmount.map { it.historyFee(segmentIndex, CreateSwapHistoryEntryParams.Fee.Kind.PAID_FROM_AMOUNT) })
    serviceCommission?.let { add(it.historyFee(segmentIndex, CreateSwapHistoryEntryParams.Fee.Kind.SERVICE_COMMISSION)) }
}

private fun FeeBase.historyFee(segmentIndex: Int, kind: CreateSwapHistoryEntryParams.Fee.Kind): CreateSwapHistoryEntryParams.Fee {
    val origin = (this as? SubmissionFee)?.submissionOrigin
    return CreateSwapHistoryEntryParams.Fee(
        segmentIndex = segmentIndex,
        asset = asset.fullId,
        amountInPlanks = amount.toString(),
        kind = kind,
        executingAccount = origin?.executingAccount?.toHexString(),
        signingAccount = origin?.signingAccount?.toHexString(),
    )
}
