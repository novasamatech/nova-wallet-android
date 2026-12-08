package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.common.utils.isNegative
import io.novafoundation.nova.common.utils.isPositive
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.Submission
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal.State
import io.novafoundation.nova.core_db.model.ExchangerAOrderWithStatusLocal
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.Status
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryEntry
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrder
import io.novafoundation.nova.feature_swap_impl.domain.swap.toHistoryStatus
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.io.IOException
import java.util.Date

internal val finalProviderStates = listOf(State.COMPLETED, State.REFUNDED, State.FAILED, State.EXPIRED)

internal fun ExchangerAOrderWithStatusLocal.toReviewOrder(): ExternalSwapOrder {
    val reviewed = order.toDomain()
    val provider = status ?: return reviewed
    return when (reviewed) {
        is ExternalSwapOrder.AwaitingDeposit, is ExternalSwapOrder.Signing -> {
            if (provider.depositClosed) {
                ExternalSwapOrder.Blocked(provider.orderId, ExternalSwapOrder.BlockReason.NOT_AWAITING_DEPOSIT)
            } else {
                reviewed
            }
        }
        else -> reviewed
    }
}

internal fun ExchangerAOrderWithStatusLocal.toExecution(): ExternalSwapExecution? {
    val created = order.created ?: return null
    val providerState = status?.state
    val depositBlocked = created.blockReason != null && order.submission == null && status?.depositClosed != true &&
        (providerState == null || providerState == State.AWAITING_DEPOSIT || providerState == State.UNKNOWN)
    val executionStatus = when {
        order.submission?.state == Submission.State.REJECTED -> Status.DEPOSIT_FAILED
        depositBlocked -> Status.DEPOSIT_BLOCKED
        providerState != null -> providerState.toExecutionStatus()
        else -> Status.AWAITING_DEPOSIT
    }

    val expectedReceive = status?.expectedReceiveAmount?.toBigDecimal()
        ?: created.amounts?.receiveAmount?.toBigDecimalOrNull()
        ?: order.estimatedReceiveAmount.toBigDecimal()

    return ExternalSwapExecution(
        orderId = created.orderId,
        payAsset = FullChainAssetId(order.payChainId, order.payAssetId),
        receiveAsset = FullChainAssetId(order.receiveChainId, order.receiveAssetId),
        payAmount = order.payAmount.toBigDecimal(),
        expectedReceiveAmount = expectedReceive,
        actualPayAmount = status?.actualPayAmount?.toBigDecimal(),
        actualReceiveAmount = status?.actualReceiveAmount?.toBigDecimal(),
        refundAmount = status?.refundAmount?.toBigDecimal(),
        depositAddress = created.deposit?.depositAddress,
        payoutAddress = order.payoutAddress,
        refundAddress = order.refundAddress,
        signedHash = order.submission?.transactionHash,
        depositTxHash = status?.depositTxHash,
        payoutTxHash = status?.payoutTxHash,
        refundTxHash = status?.refundTxHash,
        status = executionStatus,
        pollAfterSeconds = if (providerState == null) created.deposit?.pollAfterSeconds else status?.pollAfterSeconds,
        updatedAt = if (executionStatus == Status.DEPOSIT_FAILED) null else status?.updatedAt?.let(::Date),
        signingAddress = order.reviewedDeposit?.signingAddress,
    )
}

internal fun ExchangerAOrderWithStatusLocal.toHistoryEntry(): SwapHistoryEntry? {
    val execution = toExecution() ?: return null
    val receive = when (execution.status) {
        Status.COMPLETED -> execution.actualReceiveAmount?.let(SwapHistoryReceive::Received) ?: SwapHistoryReceive.Unknown
        Status.REFUNDED -> execution.refundAmount?.let(SwapHistoryReceive::Refunded) ?: SwapHistoryReceive.Unknown
        Status.AWAITING_DEPOSIT, Status.CONFIRMING, Status.EXCHANGING, Status.ON_HOLD, Status.UNKNOWN -> {
            SwapHistoryReceive.Estimated(execution.expectedReceiveAmount)
        }
        Status.FAILED, Status.EXPIRED, Status.DEPOSIT_FAILED, Status.DEPOSIT_BLOCKED -> SwapHistoryReceive.Unknown
    }
    return SwapHistoryEntry(
        id = SwapHistoryItemId(order.metaId, order.reviewId),
        createdAt = order.createdAt ?: status?.createdAt ?: order.reviewedDeposit?.confirmedAt,
        assetIn = execution.payAsset,
        assetOut = execution.receiveAsset,
        amountIn = execution.actualPayAmount ?: execution.payAmount,
        receive = receive,
        status = execution.toHistoryStatus(),
    )
}

internal fun mapRemoteOrderStateToLocal(remoteState: String): State = when (remoteState) {
    "awaiting_deposit" -> State.AWAITING_DEPOSIT
    "confirming" -> State.CONFIRMING
    "exchanging" -> State.EXCHANGING
    "completed" -> State.COMPLETED
    "refunded" -> State.REFUNDED
    "failed" -> State.FAILED
    "on_hold" -> State.ON_HOLD
    "expired" -> State.EXPIRED
    else -> State.UNKNOWN
}

private fun State.toExecutionStatus(): Status = when (this) {
    State.AWAITING_DEPOSIT -> Status.AWAITING_DEPOSIT
    State.CONFIRMING -> Status.CONFIRMING
    State.EXCHANGING -> Status.EXCHANGING
    State.COMPLETED -> Status.COMPLETED
    State.REFUNDED -> Status.REFUNDED
    State.FAILED -> Status.FAILED
    State.ON_HOLD -> Status.ON_HOLD
    State.EXPIRED -> Status.EXPIRED
    State.UNKNOWN -> Status.UNKNOWN
}

@Throws(IOException::class)
internal fun ExchangerAOrderStatusRemote.mapToStatus(saved: ExchangerAOrderWithStatusLocal): ExchangerAOrderStatusLocal {
    val localOrder = saved.order
    val created = checkNotNull(localOrder.created)
    val savedDeposit = created.deposit?.depositAddress
    if (orderId != created.orderId || payoutAddress != null && payoutAddress != localOrder.payoutAddress ||
        refundAddress != null && refundAddress != localOrder.refundAddress ||
        depositAddress != null && savedDeposit != null && depositAddress != savedDeposit
    ) {
        throw IOException("Exchange status does not match the saved order")
    }
    val newState = mapRemoteOrderStateToLocal(state)
    val last = saved.status
    val updatedMillis = updatedAt?.time
    val previousUpdate = last?.updatedAt
    if (last != null) {
        if (last.state in finalProviderStates || updatedMillis != null && previousUpdate != null && updatedMillis < previousUpdate) return last
        if (last.depositClosed && last.state != State.AWAITING_DEPOSIT && newState == State.AWAITING_DEPOSIT) return last
        if (last.state == State.EXCHANGING && newState == State.CONFIRMING) return last
    }

    val pollDelay = if (newState in finalProviderStates) null else pollAfterSeconds
    if (pollDelay != null && pollDelay <= 0) throw IOException("Invalid exchange status polling interval")
    val actualPayAmount = payAmount.actual?.validAmount() ?: last?.actualPayAmount
    val depositHash = depositTxHash?.takeUnless(String::isBlank) ?: last?.depositTxHash
    val depositClosed = when (newState) {
        State.AWAITING_DEPOSIT, State.UNKNOWN -> last?.depositClosed == true || depositHash != null || actualPayAmount?.toBigDecimal()?.isPositive == true
        State.CONFIRMING, State.EXCHANGING, State.ON_HOLD, State.COMPLETED, State.REFUNDED, State.FAILED, State.EXPIRED -> true
    }
    return ExchangerAOrderStatusLocal(
        orderId = orderId,
        state = newState,
        depositClosed = depositClosed,
        pollAfterSeconds = pollDelay,
        expectedPayAmount = payAmount.expected?.validAmount() ?: last?.expectedPayAmount,
        expectedReceiveAmount = receiveAmount.expected?.validAmount() ?: last?.expectedReceiveAmount,
        actualPayAmount = actualPayAmount,
        actualReceiveAmount = receiveAmount.actual?.validAmount() ?: last?.actualReceiveAmount,
        refundAmount = refund.amount?.validAmount() ?: last?.refundAmount,
        depositTxHash = depositHash,
        payoutTxHash = payoutTxHash?.takeUnless(String::isBlank) ?: last?.payoutTxHash,
        refundTxHash = refund.txHash?.takeUnless(String::isBlank) ?: last?.refundTxHash,
        createdAt = createdAt?.time ?: last?.createdAt,
        updatedAt = updatedMillis ?: last?.updatedAt,
    )
}

@Throws(IOException::class)
private fun String.validAmount(): String {
    val amount = toBigDecimalOrNull()
    if (amount == null || amount.isNegative) throw IOException("Invalid amount in exchange status")
    return this
}
