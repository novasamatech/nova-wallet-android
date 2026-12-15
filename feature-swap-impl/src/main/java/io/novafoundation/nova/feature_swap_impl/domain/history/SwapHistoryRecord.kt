package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetIdWithAmount
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import java.math.BigDecimal

data class SwapHistoryRecord(
    val id: SwapHistoryItemId,
    val amountIn: BigDecimal,
    val estimatedAmountOut: BigDecimal,
    val createdAt: Long?,
    val steps: List<SwapHistoryStep>,
    val slippage: Double = 0.0,
    val submissionFees: Map<Int, ChainAssetIdWithAmount> = emptyMap(),
    val isTrackingUnavailable: Boolean = false,
) {

    val latestOrderAttempt: SwapHistoryStep.ExchangerA.OrderAttempt?
        get() = (steps.last() as? SwapHistoryStep.ExchangerA)?.latestAttempt

    val externalExecution: ExternalSwapExecution?
        get() = (latestOrderAttempt?.state as? ExternalSwapHistoryState.Created)?.execution

    val needsTrackingRecovery: Boolean
        get() {
            val order = externalExecution ?: return false
            if (order.isFinished || order.hasProviderDeposit) return false
            if (order.status == ExternalSwapExecution.Status.UNKNOWN) return true
            if (order.status != ExternalSwapExecution.Status.AWAITING_DEPOSIT) return false
            if (order.signedHash == null) return false

            return isTrackingUnavailable || order.depositState == ExternalSwapExecution.DepositState.SubmissionUnknown
        }

    val completedOnChainSteps: List<SwapHistoryStep.OnChain>
        get() = steps.filterIsInstance<SwapHistoryStep.OnChain>().takeWhile { it.status == Status.COMPLETED }

    val simulation: ChangeNowSimulation
        get() = (steps.lastOrNull() as? SwapHistoryStep.ExchangerA)?.simulation ?: ChangeNowSimulation.DISABLED

    val continuation: SwapContinuation
        get() = resolveContinuation()

    private val previousStepsComplete: Boolean
        get() = steps.dropLast(1).all { it.status == Status.COMPLETED }

    val assetIn: FullChainAssetId
        get() = steps.first().assetIn.id

    val assetOut: FullChainAssetId
        get() = steps.last().assetOut.id

    val status: Status
        get() {
            val lastStep = steps.last()
            if (previousStepsComplete && lastStep is SwapHistoryStep.ExchangerA && lastStep.attempts.isNotEmpty()) return lastStep.status

            val onChainStatuses = steps.filterIsInstance<SwapHistoryStep.OnChain>().map { it.status }
            return when {
                steps.all { it.status == Status.COMPLETED } -> Status.COMPLETED
                onChainStatuses.any { it == Status.FAILED } -> Status.FAILED
                onChainStatuses.any { it == Status.UNKNOWN } -> Status.UNKNOWN
                onChainStatuses.all { it == Status.NOT_STARTED } -> Status.NOT_STARTED
                else -> Status.PENDING
            }
        }

    val isActive: Boolean
        get() = when (status) {
            Status.PENDING, Status.ON_HOLD, Status.UNKNOWN -> true
            Status.NOT_STARTED, Status.COMPLETED, Status.REFUNDED, Status.FAILED, Status.EXPIRED -> false
        }

    val receive: SwapHistoryReceive
        get() {
            if (previousStepsComplete) return steps.last().receive(estimatedAmountOut)

            return when (status) {
                Status.FAILED, Status.EXPIRED -> SwapHistoryReceive.Unknown
                Status.NOT_STARTED, Status.PENDING, Status.COMPLETED, Status.REFUNDED, Status.ON_HOLD, Status.UNKNOWN ->
                    SwapHistoryReceive.Estimated(estimatedAmountOut)
            }
        }

    val pay: SwapHistoryPay
        get() {
            return when (val firstStep = steps.first()) {
                is SwapHistoryStep.ExchangerA -> firstStep.pay(amountIn)
                is SwapHistoryStep.OnChain -> {
                    val spent = firstStep.execution?.actualSpentAmountInPlanks
                    val precision = firstStep.assetIn.chainAsset?.precision
                    if (spent != null && precision != null) {
                        SwapHistoryPay.Paid(spent.toBigDecimal().movePointLeft(precision.value))
                    } else {
                        SwapHistoryPay.Estimated(amountIn)
                    }
                }
            }
        }

    fun createdOrderKeys(): Set<OrderAttemptKey> = steps.filterIsInstance<SwapHistoryStep.ExchangerA>()
        .flatMap { it.createdOrderKeys() }
        .toSet()

    enum class Status {
        NOT_STARTED, PENDING, COMPLETED, REFUNDED, FAILED, ON_HOLD, EXPIRED, UNKNOWN
    }
}
