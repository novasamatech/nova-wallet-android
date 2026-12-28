package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.common.utils.isNonPositive
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_wallet_api.domain.model.planksFromAmount
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.ext.fullId
import java.math.BigInteger

data class SwapHistoryRepeat(
    val assetIn: FullChainAssetId,
    val assetOut: FullChainAssetId,
    val specifiedAmountPlanks: BigInteger,
    val direction: SwapDirection = SwapDirection.SPECIFIED_IN,
)

fun SwapHistoryRecord.repeatParams(): SwapHistoryRepeat? {
    val input = when (status) {
        SwapHistoryRecord.Status.COMPLETED -> confirmedInput()
        SwapHistoryRecord.Status.REFUNDED -> refundInput()
        SwapHistoryRecord.Status.FAILED, SwapHistoryRecord.Status.EXPIRED -> unspentInput()
        SwapHistoryRecord.Status.NOT_STARTED, SwapHistoryRecord.Status.PENDING, SwapHistoryRecord.Status.PARTIALLY_COMPLETED,
        SwapHistoryRecord.Status.ON_HOLD, SwapHistoryRecord.Status.UNKNOWN -> null
    } ?: return null
    if (input.specifiedAmountPlanks.isNonPositive || input.assetIn == assetOut || input.assetOut != assetOut) return null

    return input
}

private fun SwapHistoryRecord.confirmedInput(): SwapHistoryRepeat? {
    val asset = when (direction) {
        SwapDirection.SPECIFIED_IN -> steps.first().assetIn
        SwapDirection.SPECIFIED_OUT -> steps.last().assetOut
    }
    val chainAsset = asset.chainAsset ?: return null
    if (requestedAmount.stripTrailingZeros().scale() > chainAsset.precision.value) return null

    return SwapHistoryRepeat(
        assetIn = assetIn,
        assetOut = assetOut,
        specifiedAmountPlanks = chainAsset.planksFromAmount(requestedAmount),
        direction = direction,
    )
}

private fun SwapHistoryRecord.initialInput(): SwapHistoryRepeat? {
    val precision = steps.first().assetIn.chainAsset?.precision?.value ?: return null
    return SwapHistoryRepeat(
        assetIn = assetIn,
        assetOut = assetOut,
        specifiedAmountPlanks = amountIn.movePointRight(precision).toBigInteger(),
    )
}

private fun SwapHistoryRecord.refundInput(): SwapHistoryRepeat? {
    val step = steps.lastOrNull() as? SwapHistoryStep.ExchangerA ?: return null
    val execution = externalExecution ?: return null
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
        specifiedAmountPlanks = receipt.receivedAmountInPlanks,
    )
}

fun ExternalSwapExecution.repeatParams(payAsset: Chain.Asset): SwapHistoryRepeat? {
    if (payAsset.fullId != this.payAsset || this.payAsset == receiveAsset) return null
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
    val specifiedAmountPlanks = amount.movePointRight(payAsset.precision.value).toBigInteger()
    if (specifiedAmountPlanks.isNonPositive) return null

    return SwapHistoryRepeat(assetIn = this.payAsset, assetOut = receiveAsset, specifiedAmountPlanks = specifiedAmountPlanks)
}
