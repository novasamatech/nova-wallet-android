package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord.Status
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_swap_impl.domain.swap.toHistoryStatus
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.math.BigDecimal

sealed interface SwapHistoryStep {

    val route: List<RouteEdge>

    val status: Status

    val assetIn: Asset
        get() = route.first().assetIn

    val assetOut: Asset
        get() = route.last().assetOut

    fun receive(estimatedAmount: BigDecimal): SwapHistoryReceive

    data class OnChain(
        override val route: List<RouteEdge>,
        val execution: SwapStepExecution?,
    ) : SwapHistoryStep {

        override val status: Status
            get() = when (execution?.state) {
                null, SwapStepExecution.State.NotSubmitted -> Status.NOT_STARTED
                SwapStepExecution.State.Signing, SwapStepExecution.State.AwaitingExecution,
                SwapStepExecution.State.OriginExecuted -> Status.PENDING
                SwapStepExecution.State.SubmissionUnknown -> Status.UNKNOWN
                SwapStepExecution.State.Failed, SwapStepExecution.State.DeliveryFailed -> Status.FAILED
                is SwapStepExecution.State.Completed -> Status.COMPLETED
            }

        override fun receive(estimatedAmount: BigDecimal): SwapHistoryReceive = when (val state = execution?.state) {
            is SwapStepExecution.State.Completed -> {
                val precision = assetOut.chainAsset?.precision
                if (precision == null) {
                    SwapHistoryReceive.Unknown
                } else {
                    SwapHistoryReceive.Received(state.receivedAmountInPlanks.toBigDecimal().movePointLeft(precision.value))
                }
            }
            SwapStepExecution.State.Failed, SwapStepExecution.State.DeliveryFailed -> SwapHistoryReceive.Unknown
            null, SwapStepExecution.State.NotSubmitted, SwapStepExecution.State.Signing,
            SwapStepExecution.State.AwaitingExecution, SwapStepExecution.State.OriginExecuted,
            SwapStepExecution.State.SubmissionUnknown -> SwapHistoryReceive.Estimated(estimatedAmount)
        }
    }

    data class ExchangerA(
        override val route: List<RouteEdge>,
        val attempts: List<OrderAttempt>,
        val simulation: ChangeNowSimulation = ChangeNowSimulation.DISABLED,
    ) : SwapHistoryStep {

        val latestAttempt: OrderAttempt?
            get() = attempts.maxByOrNull { it.attemptIndex }

        override val status: Status
            get() = when (val state = latestAttempt?.state) {
                null -> Status.NOT_STARTED
                ExternalSwapHistoryState.Creating -> Status.PENDING
                ExternalSwapHistoryState.CreationPending -> Status.UNKNOWN
                is ExternalSwapHistoryState.Created -> state.execution.toHistoryStatus()
            }

        override fun receive(estimatedAmount: BigDecimal): SwapHistoryReceive = when (val state = latestAttempt?.state) {
            null, ExternalSwapHistoryState.Creating, ExternalSwapHistoryState.CreationPending -> SwapHistoryReceive.Estimated(estimatedAmount)
            is ExternalSwapHistoryState.Created -> when (state.execution.status) {
                ExternalSwapExecution.Status.COMPLETED -> state.execution.actualReceiveAmount?.let(SwapHistoryReceive::Received) ?: SwapHistoryReceive.Unknown
                ExternalSwapExecution.Status.REFUNDED -> state.execution.refundAmount?.let(SwapHistoryReceive::Refunded) ?: SwapHistoryReceive.Unknown
                ExternalSwapExecution.Status.FAILED, ExternalSwapExecution.Status.EXPIRED,
                ExternalSwapExecution.Status.DEPOSIT_FAILED, ExternalSwapExecution.Status.DEPOSIT_BLOCKED -> SwapHistoryReceive.Unknown
                ExternalSwapExecution.Status.AWAITING_DEPOSIT, ExternalSwapExecution.Status.CONFIRMING, ExternalSwapExecution.Status.EXCHANGING,
                ExternalSwapExecution.Status.ON_HOLD, ExternalSwapExecution.Status.UNKNOWN ->
                    SwapHistoryReceive.Estimated(state.execution.expectedReceiveAmount)
            }
        }

        fun pay(estimatedAmount: BigDecimal): SwapHistoryPay = when (val state = latestAttempt?.state) {
            null, ExternalSwapHistoryState.Creating, ExternalSwapHistoryState.CreationPending -> SwapHistoryPay.Estimated(estimatedAmount)
            is ExternalSwapHistoryState.Created -> state.execution.actualPayAmount?.let(SwapHistoryPay::Paid) ?: SwapHistoryPay.Estimated(estimatedAmount)
        }

        fun createdOrderKeys(): Set<OrderAttemptKey> = attempts.filter { it.state is ExternalSwapHistoryState.Created }.mapTo(mutableSetOf()) { it.key }

        data class OrderAttempt(val attemptIndex: Int, val key: OrderAttemptKey, val state: ExternalSwapHistoryState)
    }

    data class RouteEdge(val exchangeType: SwapExchangeType, val assetIn: Asset, val assetOut: Asset, val poolId: String?)

    data class Asset(val id: FullChainAssetId, val chainAsset: Chain.Asset?)
}
