package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.feature_swap_impl.domain.exchanger.isSimulatedOrderId
import io.novafoundation.nova.common.utils.isNegative
import io.novafoundation.nova.common.utils.isPositive
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.Submission
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal.State
import io.novafoundation.nova.core_db.model.ExchangerAOrderWithStatus
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.DepositState
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.Status
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrder
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.io.IOException
import java.util.Date

internal val finalProviderStates = listOf(State.COMPLETED, State.REFUNDED, State.FAILED, State.EXPIRED)

internal fun ExchangerAOrderWithStatus.toReviewOrder(): ExternalSwapOrder {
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

internal fun ExchangerAOrderWithStatus.toExecution(): ExternalSwapExecution? {
    val created = order.created ?: return null
    val providerState = status?.state
    val executionStatus = mapExternalSwapExecutionStatus(
        submission = order.submission?.state,
        blockReason = created.blockReason,
        providerState = providerState,
        depositClosed = status?.depositClosed,
    )

    val expectedReceive = status?.expectedReceiveAmount?.toBigDecimal()
        ?: created.amounts?.receiveAmount?.toBigDecimalOrNull()
        ?: order.estimatedReceiveAmount.toBigDecimal()

    return ExternalSwapExecution(
        orderId = created.orderId,
        payAsset = FullChainAssetId(chainId = order.payChainId, assetId = order.payAssetId),
        receiveAsset = FullChainAssetId(chainId = order.receiveChainId, assetId = order.receiveAssetId),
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
        depositState = depositState(),
        isClosedByProvider = providerState in finalProviderStates,
    )
}

internal fun mapExternalSwapExecutionStatus(
    submission: Submission.State?,
    blockReason: ExchangerAOrderLocal.BlockReason?,
    providerState: State?,
    depositClosed: Boolean?,
): Status {
    val depositBlocked = blockReason != null && submission == null && depositClosed != true &&
        (providerState == null || providerState == State.AWAITING_DEPOSIT || providerState == State.UNKNOWN)
    return when {
        isDepositRejected(submission, providerState, depositClosed) -> Status.DEPOSIT_FAILED
        depositBlocked -> Status.DEPOSIT_BLOCKED
        providerState != null -> providerState.toExecutionStatus()
        else -> Status.AWAITING_DEPOSIT
    }
}

/** The provider can still receive a deposit that looked rejected locally. An expired order did not get one. */
private fun isDepositRejected(submission: Submission.State?, providerState: State?, depositClosed: Boolean?): Boolean {
    return submission == Submission.State.REJECTED && (depositClosed != true || providerState == State.EXPIRED)
}

private fun ExchangerAOrderWithStatus.depositState(): DepositState {
    val submission = order.submission
    val created = order.created
    if (created != null && isSimulatedOrderId(created.orderId)) return DepositState.Simulated
    val provider = status
    if (isDepositRejected(submission?.state, provider?.state, provider?.depositClosed)) return DepositState.Rejected
    if (provider?.depositClosed == true) {
        // A later unknown status retains the deposit already acknowledged by the provider.
        return when (provider.state) {
            State.FAILED, State.EXPIRED -> DepositState.Closed
            State.AWAITING_DEPOSIT, State.CONFIRMING, State.EXCHANGING, State.COMPLETED,
            State.REFUNDED, State.ON_HOLD, State.UNKNOWN -> DepositState.ProviderConfirmed
        }
    }

    return when (submission?.state) {
        Submission.State.BROADCASTING -> DepositState.SubmissionUnknown
        Submission.State.SUBMITTED -> DepositState.Submitted
        Submission.State.REJECTED -> DepositState.Rejected
        Submission.State.SIGNING -> DepositState.Signing
        null, Submission.State.CANCELLED -> {
            when {
                submission?.transactionHash != null -> DepositState.SubmissionUnknown
                created?.deposit != null && created.blockReason == null -> DepositState.ReadyToSubmit
                else -> DepositState.Closed
            }
        }
    }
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
internal fun ExchangerAOrderStatusRemote.mapToStatus(saved: ExchangerAOrderWithStatus): ExchangerAOrderStatusLocal {
    val localOrder = saved.order
    val created = checkNotNull(localOrder.created)
    val savedDeposit = created.deposit?.depositAddress
    val addressesMatch = payoutAddress?.matchesOrderAddress(localOrder.payoutAddress) != false &&
        refundAddress?.matchesOrderAddress(localOrder.refundAddress) != false &&
        (depositAddress == null || savedDeposit == null || depositAddress.matchesOrderAddress(savedDeposit))
    if (orderId != created.orderId || !addressesMatch) {
        throw IOException("Exchange status does not match the saved order")
    }
    val newState = mapRemoteOrderStateToLocal(state)
    val last = saved.status
    val updatedMillis = updatedAt?.time
    val previousUpdate = last?.updatedAt
    if (last != null) {
        if (updatedMillis != null && previousUpdate != null && updatedMillis < previousUpdate) return last
        if (last.state in finalProviderStates) {
            return if (newState == last.state) fillMissingResult(last) else last
        }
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

// A terminal order can get its transfer details later. Its result and timestamps are already final.
@Throws(IOException::class)
private fun ExchangerAOrderStatusRemote.fillMissingResult(saved: ExchangerAOrderStatusLocal): ExchangerAOrderStatusLocal {
    val depositHash = depositTxHash?.takeUnless(String::isBlank)
    if (saved.depositTxHash.conflictsWith(depositHash) || saved.actualPayAmount.conflictsWithAmount(payAmount.actual)) return saved

    val paid = saved.actualPayAmount ?: payAmount.actual?.validAmount()
    val deposit = saved.depositTxHash ?: depositHash
    return when (saved.state) {
        State.COMPLETED -> {
            val hash = payoutTxHash?.takeUnless(String::isBlank)
            if (saved.payoutTxHash.conflictsWith(hash) || saved.actualReceiveAmount.conflictsWithAmount(receiveAmount.actual)) return saved

            saved.copy(
                actualPayAmount = paid,
                depositTxHash = deposit,
                actualReceiveAmount = saved.actualReceiveAmount ?: receiveAmount.actual?.validAmount(),
                payoutTxHash = saved.payoutTxHash ?: hash,
            )
        }
        State.REFUNDED -> {
            val hash = refund.txHash?.takeUnless(String::isBlank)
            if (saved.refundTxHash.conflictsWith(hash) || saved.refundAmount.conflictsWithAmount(refund.amount)) return saved

            saved.copy(
                actualPayAmount = paid,
                depositTxHash = deposit,
                refundAmount = saved.refundAmount ?: refund.amount?.validAmount(),
                refundTxHash = saved.refundTxHash ?: hash,
            )
        }
        else -> saved
    }
}

private fun String?.conflictsWith(incoming: String?): Boolean = this != null && incoming != null && this != incoming

private fun String?.conflictsWithAmount(incoming: String?): Boolean =
    this != null && incoming != null && incoming.toBigDecimalOrNull()?.compareTo(toBigDecimal()) != 0

@Throws(IOException::class)
private fun String.validAmount(): String {
    val amount = toBigDecimalOrNull()
    if (amount == null || amount.isNegative) throw IOException("Invalid amount in exchange status")
    return this
}
