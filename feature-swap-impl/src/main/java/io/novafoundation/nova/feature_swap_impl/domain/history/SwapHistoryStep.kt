package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationFeeDisplayData.SwapFeeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapRouteEdgeId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord.Status
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_swap_impl.domain.swap.toHistoryStatus
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import java.math.BigDecimal
import java.math.BigInteger
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetIdWithAmount

sealed interface SwapHistoryStep {

    val route: List<RouteEdge>

    val estimatedAmountInPlanks: BigInteger?

    val estimatedAmountOutPlanks: BigInteger?

    val networkFees: List<NetworkFee>

    val status: Status

    val recordedPay: SwapHistoryPay.Known?

    val assetIn: Asset
        get() = route.first().assetIn

    val assetOut: Asset
        get() = route.last().assetOut

    fun receive(estimatedAmount: BigDecimal?): SwapHistoryReceive

    data class OnChain(
        override val route: List<RouteEdge>,
        val execution: SwapStepExecution?,
        override val estimatedAmountInPlanks: BigInteger? = null,
        override val estimatedAmountOutPlanks: BigInteger? = null,
        override val networkFees: List<NetworkFee> = emptyList(),
    ) : SwapHistoryStep {

        override val status: Status
            get() = execution?.historyStatus ?: Status.NOT_STARTED

        override val recordedPay: SwapHistoryPay.Paid?
            get() {
                val spent = execution?.actualSpentAmountInPlanks ?: return null
                return assetIn.chainAsset?.amountFromPlanks(spent)?.let(SwapHistoryPay::Paid)
            }

        val receivedAmount: BigDecimal?
            get() {
                val receipt = execution?.state as? SwapStepExecution.State.Completed ?: return null
                val precision = assetOut.chainAsset?.precision ?: return null
                return receipt.receivedAmountInPlanks.toBigDecimal().movePointLeft(precision.value)
            }

        override fun receive(estimatedAmount: BigDecimal?): SwapHistoryReceive = when (execution?.state) {
            is SwapStepExecution.State.Completed -> receivedAmount?.let(SwapHistoryReceive::Received) ?: SwapHistoryReceive.Unknown
            SwapStepExecution.State.Failed, SwapStepExecution.State.DeliveryFailed -> SwapHistoryReceive.Unknown
            null, SwapStepExecution.State.NotSubmitted, SwapStepExecution.State.Signing,
            SwapStepExecution.State.AwaitingExecution, SwapStepExecution.State.OriginExecuted,
            SwapStepExecution.State.SubmissionUnknown ->
                estimatedAmount?.let(SwapHistoryReceive::Estimated) ?: SwapHistoryReceive.Unknown
        }
    }

    data class ExchangerA(
        override val route: List<RouteEdge>,
        val attempts: List<OrderAttempt>,
        val simulation: ChangeNowSimulation = ChangeNowSimulation.DISABLED,
        override val estimatedAmountInPlanks: BigInteger? = null,
        override val estimatedAmountOutPlanks: BigInteger? = null,
        override val networkFees: List<NetworkFee> = emptyList(),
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

        override val recordedPay: SwapHistoryPay.Known?
            get() {
                val order = (latestAttempt?.state as? ExternalSwapHistoryState.Created)?.execution ?: return null
                return order.actualPayAmount?.let(SwapHistoryPay::Paid) ?: SwapHistoryPay.Estimated(order.payAmount)
            }

        override fun receive(estimatedAmount: BigDecimal?): SwapHistoryReceive = when (val state = latestAttempt?.state) {
            null, ExternalSwapHistoryState.Creating, ExternalSwapHistoryState.CreationPending ->
                estimatedAmount?.let(SwapHistoryReceive::Estimated) ?: SwapHistoryReceive.Unknown
            is ExternalSwapHistoryState.Created -> state.execution.historyReceive()
        }

        fun createdOrderKeys(): Set<OrderAttemptKey> = attempts.filter { it.state is ExternalSwapHistoryState.Created }.mapTo(mutableSetOf()) { it.key }

        data class OrderAttempt(val attemptIndex: Int, val key: OrderAttemptKey, val state: ExternalSwapHistoryState)
    }

    data class NetworkFee(
        val type: SwapFeeType,
        val amount: ChainAssetIdWithAmount,
        val isEstimated: Boolean = true,
    )

    data class RouteEdge(val exchangeType: SwapExchangeType, val assetIn: Asset, val assetOut: Asset, val poolId: String?)

    data class Asset(val id: FullChainAssetId, val chainAsset: Chain.Asset?)
}

internal fun List<SwapHistoryStep>.route(): List<SwapRouteEdgeId> = flatMap { step ->
    step.route.map { edge ->
        SwapRouteEdgeId(from = edge.assetIn.id, to = edge.assetOut.id, exchangeType = edge.exchangeType, pool = edge.poolId)
    }
}
