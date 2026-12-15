package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.common.utils.isNonPositive
import io.novafoundation.nova.common.utils.isPositive
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.ext.fullId
import java.math.BigInteger

data class SwapHistoryRepeat(
    val assetIn: FullChainAssetId,
    val assetOut: FullChainAssetId,
    val amountInPlanks: BigInteger,
)

fun SwapHistoryRecord.repeatParams(): SwapHistoryRepeat? {
    val input = when (status) {
        SwapHistoryRecord.Status.COMPLETED -> initialInput()
        SwapHistoryRecord.Status.REFUNDED -> refundInput()
        SwapHistoryRecord.Status.FAILED, SwapHistoryRecord.Status.EXPIRED -> unspentInput()
        SwapHistoryRecord.Status.NOT_STARTED, SwapHistoryRecord.Status.PENDING,
        SwapHistoryRecord.Status.ON_HOLD, SwapHistoryRecord.Status.UNKNOWN -> null
    } ?: return null
    if (input.amountInPlanks.isNonPositive || input.assetIn == assetOut || input.assetOut != assetOut) return null

    return input
}

private fun SwapHistoryRecord.initialInput(): SwapHistoryRepeat? {
    val precision = steps.first().assetIn.chainAsset?.precision?.value ?: return null
    return SwapHistoryRepeat(
        assetIn = assetIn,
        assetOut = assetOut,
        amountInPlanks = amountIn.movePointRight(precision).toBigInteger(),
    )
}

private fun SwapHistoryRecord.refundInput(): SwapHistoryRepeat? {
    val step = steps.lastOrNull() as? SwapHistoryStep.ExchangerA ?: return null
    val execution = (step.latestAttempt?.state as? ExternalSwapHistoryState.Created)?.execution ?: return null
    val payAsset = step.assetIn.chainAsset ?: return null
    return execution.repeatParams(payAsset)
}

private fun SwapHistoryRecord.unspentInput(): SwapHistoryRepeat? {
    val completed = steps.takeWhile { it.status == SwapHistoryRecord.Status.COMPLETED }
    val uncompleted = steps.drop(completed.size)
    if (uncompleted.isEmpty()) return null
    val failedStep = uncompleted.first()
    val canRepeat = when (failedStep) {
        is SwapHistoryStep.OnChain -> failedStep.execution?.state == SwapStepExecution.State.Failed
        is SwapHistoryStep.ExchangerA -> {
            val execution = (failedStep.latestAttempt?.state as? ExternalSwapHistoryState.Created)?.execution ?: return null
            val payAsset = failedStep.assetIn.chainAsset ?: return null
            return execution.repeatParams(payAsset)
        }
    }
    if (!canRepeat) return null
    if (completed.isEmpty()) return initialInput()
    val last = completed.last() as? SwapHistoryStep.OnChain ?: return null
    val receipt = last.execution?.state as? SwapStepExecution.State.Completed ?: return null
    return SwapHistoryRepeat(
        assetIn = last.assetOut.id,
        assetOut = assetOut,
        amountInPlanks = receipt.receivedAmountInPlanks,
    )
}

fun ExternalSwapExecution.repeatParams(payAsset: Chain.Asset): SwapHistoryRepeat? {
    if (payAsset.fullId != this.payAsset || this.payAsset == receiveAsset) return null
    val hasProviderDeposit = depositTxHash != null || actualPayAmount?.isPositive == true
    val amount = when (status) {
        ExternalSwapExecution.Status.REFUNDED -> refundAmount
        ExternalSwapExecution.Status.DEPOSIT_FAILED -> payAmount.takeIf {
            depositState == ExternalSwapExecution.DepositState.Rejected && !hasProviderDeposit
        }
        ExternalSwapExecution.Status.DEPOSIT_BLOCKED, ExternalSwapExecution.Status.EXPIRED -> payAmount.takeIf {
            signedHash == null && !hasProviderDeposit && (depositState == ExternalSwapExecution.DepositState.Closed || isSimulated)
        }
        ExternalSwapExecution.Status.AWAITING_DEPOSIT, ExternalSwapExecution.Status.CONFIRMING,
        ExternalSwapExecution.Status.EXCHANGING, ExternalSwapExecution.Status.COMPLETED,
        ExternalSwapExecution.Status.FAILED, ExternalSwapExecution.Status.ON_HOLD, ExternalSwapExecution.Status.UNKNOWN -> null
    } ?: return null
    val amountInPlanks = amount.movePointRight(payAsset.precision.value).toBigInteger()
    if (amountInPlanks.isNonPositive) return null

    return SwapHistoryRepeat(assetIn = this.payAsset, assetOut = receiveAsset, amountInPlanks = amountInPlanks)
}
