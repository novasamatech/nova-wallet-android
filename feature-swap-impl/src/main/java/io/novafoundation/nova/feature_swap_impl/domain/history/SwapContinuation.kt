package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.common.utils.isNonPositive
import io.novafoundation.nova.common.utils.isPositive
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetIdWithAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount

sealed interface SwapContinuation {

    data object Unavailable : SwapContinuation

    data class Available(
        val firstStep: Int,
        val funding: Funding,
        val order: Order,
    ) : SwapContinuation

    sealed interface Funding {

        data object Direct : Funding

        data class Received(val credit: ChainAssetIdWithAmount) : Funding
    }

    sealed interface Order {

        data object New : Order

        data class CreationInterrupted(val key: OrderAttemptKey) : Order

        data class Unpaid(val key: OrderAttemptKey, val execution: ExternalSwapExecution) : Order
    }
}

// A balance is only a spending constraint. Only a contiguous prefix of proven receipts can advance a route.
internal fun SwapHistoryRecord.resolveContinuation(): SwapContinuation {
    val external = steps.lastOrNull() as? SwapHistoryStep.ExchangerA ?: return SwapContinuation.Unavailable
    if (external.simulation == ChangeNowSimulation.UNSUPPORTED) return SwapContinuation.Unavailable
    val prefix = steps.dropLast(1)
    if (prefix.any { it !is SwapHistoryStep.OnChain }) return SwapContinuation.Unavailable
    val completed = prefix.takeWhile { it.status == SwapHistoryRecord.Status.COMPLETED }
    val remaining = prefix.drop(completed.size)
    if (remaining.any { it.status != SwapHistoryRecord.Status.NOT_STARTED }) return SwapContinuation.Unavailable
    if (remaining.filterIsInstance<SwapHistoryStep.OnChain>().any { it.execution?.signedHash != null }) return SwapContinuation.Unavailable
    if (remaining.isNotEmpty() && external.attempts.isNotEmpty()) return SwapContinuation.Unavailable
    if (steps.zipWithNext().any { (left, right) -> left.assetOut.id != right.assetIn.id }) return SwapContinuation.Unavailable

    val attempt = external.latestAttempt
    if (attempt != null && attempt.key.metaAccountId != id.metaAccountId) return SwapContinuation.Unavailable
    val order = when (val state = attempt?.state) {
        null -> SwapContinuation.Order.New
        ExternalSwapHistoryState.Creating -> return SwapContinuation.Unavailable
        ExternalSwapHistoryState.CreationPending -> SwapContinuation.Order.CreationInterrupted(attempt.key)
        is ExternalSwapHistoryState.Created -> {
            val execution = state.execution
            if (execution.depositState != ExternalSwapExecution.DepositState.ReadyToSubmit) return SwapContinuation.Unavailable
            if (execution.status != ExternalSwapExecution.Status.AWAITING_DEPOSIT || execution.signedHash != null) return SwapContinuation.Unavailable
            if (execution.depositTxHash != null || execution.actualPayAmount?.isPositive == true) return SwapContinuation.Unavailable
            if (execution.payAsset != external.assetIn.id || execution.receiveAsset != external.assetOut.id) return SwapContinuation.Unavailable

            SwapContinuation.Order.Unpaid(key = attempt.key, execution = execution)
        }
    }
    val funding = if (completed.isEmpty()) {
        if (prefix.isNotEmpty() || attempt == null) return SwapContinuation.Unavailable
        SwapContinuation.Funding.Direct
    } else {
        val last = completed.last() as SwapHistoryStep.OnChain
        val receipt = last.execution?.state as? SwapStepExecution.State.Completed ?: return SwapContinuation.Unavailable
        if (receipt.receivedAmountInPlanks.isNonPositive) return SwapContinuation.Unavailable

        SwapContinuation.Funding.Received(last.assetOut.id.withAmount(receipt.receivedAmountInPlanks))
    }

    return SwapContinuation.Available(firstStep = completed.size, funding = funding, order = order)
}
