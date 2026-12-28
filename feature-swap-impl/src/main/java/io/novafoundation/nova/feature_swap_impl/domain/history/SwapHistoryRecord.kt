package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetIdWithAmount
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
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
    val requestedAmount: BigDecimal = amountIn,
    val direction: SwapDirection = SwapDirection.SPECIFIED_IN,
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
        get() = resolveSwapHistoryStatus(
            stepStatuses = steps.map { it.status },
            onChainStatuses = steps.filterIsInstance<SwapHistoryStep.OnChain>().map { it.status },
            lastStepHasOrderAttempt = (steps.last() as? SwapHistoryStep.ExchangerA)?.attempts?.isNotEmpty() == true,
        )

    val isActive: Boolean
        get() = status.isActive

    val receive: SwapHistoryReceive
        get() {
            if (previousStepsComplete) return steps.last().receive(estimatedAmountOut)

            return when (status) {
                Status.FAILED, Status.EXPIRED -> SwapHistoryReceive.Unknown
                Status.NOT_STARTED, Status.PENDING, Status.PARTIALLY_COMPLETED, Status.COMPLETED, Status.REFUNDED, Status.ON_HOLD, Status.UNKNOWN ->
                    SwapHistoryReceive.Estimated(estimatedAmountOut)
            }
        }

    val pay: SwapHistoryPay.Known
        get() = steps.first().recordedPay ?: SwapHistoryPay.Estimated(amountIn)

    fun hasUnknownDelayedResult(now: Long): Boolean {
        return status == Status.PENDING && steps.any { it is SwapHistoryStep.OnChain && it.execution?.hasUnknownResult(now) == true }
    }

    fun stepPay(index: Int): SwapHistoryPay {
        val step = steps[index]
        step.recordedPay?.let { return it }
        val estimated = step.estimatedAmountInPlanks?.let { step.assetIn.chainAsset?.amountFromPlanks(it) }
            ?: amountIn.takeIf { index == 0 }
        return estimated?.let(SwapHistoryPay::Estimated) ?: SwapHistoryPay.Unknown
    }

    fun stepReceive(index: Int): SwapHistoryReceive {
        val step = steps[index]
        val estimated = step.estimatedAmountOutPlanks?.let { step.assetOut.chainAsset?.amountFromPlanks(it) }
            ?: estimatedAmountOut.takeIf { index == steps.lastIndex }
        return step.receive(estimated)
    }

    fun createdOrderKeys(): Set<OrderAttemptKey> = steps.filterIsInstance<SwapHistoryStep.ExchangerA>()
        .flatMap { it.createdOrderKeys() }
        .toSet()

    enum class Status {
        NOT_STARTED, PENDING, PARTIALLY_COMPLETED, COMPLETED, REFUNDED, FAILED, ON_HOLD, EXPIRED, UNKNOWN
    }
}
