package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.common.utils.isNegative
import io.novafoundation.nova.common.utils.isPositive
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.Submission
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderWithStatusLocal
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.Status
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrder
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.io.IOException
import java.util.Date

internal val finalProviderStates = listOf("completed", "refunded", "failed", "expired")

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
    val executionStatus = when {
        order.submission?.state == Submission.State.REJECTED -> Status.DEPOSIT_FAILED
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

private fun String.toExecutionStatus(): Status = when (this) {
    "awaiting_deposit" -> Status.AWAITING_DEPOSIT
    "confirming" -> Status.CONFIRMING
    "exchanging" -> Status.EXCHANGING
    "completed" -> Status.COMPLETED
    "refunded" -> Status.REFUNDED
    "failed" -> Status.FAILED
    "on_hold" -> Status.ON_HOLD
    "expired" -> Status.EXPIRED
    else -> Status.UNKNOWN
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
    val last = saved.status
    val updatedMillis = updatedAt?.time
    val previousUpdate = last?.updatedAt
    if (last != null) {
        if (last.state in finalProviderStates || updatedMillis != null && previousUpdate != null && updatedMillis < previousUpdate) return last
        if (last.depositClosed && last.state != "awaiting_deposit" && state == "awaiting_deposit") return last
        if (last.state == "exchanging" && state == "confirming") return last
    }

    val pollDelay = if (state in finalProviderStates) null else pollAfterSeconds
    if (pollDelay != null && pollDelay <= 0) throw IOException("Invalid exchange status polling interval")
    val actualPayAmount = payAmount.actual?.validAmount() ?: last?.actualPayAmount
    val depositHash = depositTxHash?.takeUnless(String::isBlank) ?: last?.depositTxHash
    val depositClosed = when (state.toExecutionStatus()) {
        Status.AWAITING_DEPOSIT, Status.UNKNOWN -> last?.depositClosed == true || depositHash != null || actualPayAmount?.toBigDecimal()?.isPositive == true
        Status.CONFIRMING, Status.EXCHANGING, Status.ON_HOLD, Status.COMPLETED, Status.REFUNDED, Status.FAILED, Status.EXPIRED, Status.DEPOSIT_FAILED -> true
    }
    return ExchangerAOrderStatusLocal(
        orderId = orderId,
        state = state,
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
