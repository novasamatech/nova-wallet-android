package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.core_db.model.SwapFeeLocal
import io.novafoundation.nova.feature_swap_impl.domain.history.CreateSwapHistoryEntryParams

fun mapSwapFeeToLocal(fee: CreateSwapHistoryEntryParams.Fee) = SwapFeeLocal(
    segmentIndex = fee.segmentIndex,
    asset = AssetAndChainId(chainId = fee.asset.chainId, assetId = fee.asset.assetId),
    amountInPlanks = fee.amountInPlanks,
    kind = when (fee.kind) {
        CreateSwapHistoryEntryParams.Fee.Kind.SUBMISSION -> SwapFeeLocal.Kind.SUBMISSION
        CreateSwapHistoryEntryParams.Fee.Kind.PAID_BY_ACCOUNT -> SwapFeeLocal.Kind.PAID_BY_ACCOUNT
        CreateSwapHistoryEntryParams.Fee.Kind.PAID_FROM_AMOUNT -> SwapFeeLocal.Kind.PAID_FROM_AMOUNT
        CreateSwapHistoryEntryParams.Fee.Kind.SERVICE_COMMISSION -> SwapFeeLocal.Kind.SERVICE_COMMISSION
    },
    executingAccount = fee.executingAccount,
    signingAccount = fee.signingAccount,
)
