package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.usesEvmTransfers
import io.novasama.substrate_sdk_android.extensions.toAccountId
import io.novasama.substrate_sdk_android.extensions.asEthereumAddress
import io.novasama.substrate_sdk_android.extensions.isValid
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.isSimulatedOrderId
import io.novasama.substrate_sdk_android.hash.isPositive
import io.novafoundation.nova.common.utils.isPositive
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.Amounts
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.BlockReason
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.Created
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.Deposit
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.Submission
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal.State
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrder
import io.novafoundation.nova.runtime.ext.isValidAddress
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.io.IOException
import java.math.BigDecimal

private fun String.isValidEvmDeposit(): Boolean = runCatching {
    val address = asEthereumAddress()
    address.isValid() && address.toAccountId().value.any { it != 0.toByte() }
}.getOrDefault(false)

// Providers may change the case of a checksummed EVM address. SS58 remains case sensitive.
internal fun String.matchesOrderAddress(expected: String): Boolean {
    if (this == expected) return true
    if (!equals(expected, ignoreCase = true)) return false

    return runCatching { asEthereumAddress().isValid() && expected.asEthereumAddress().isValid() }.getOrDefault(false)
}

@Throws(ExchangerAIncompleteOrder::class)
internal fun ExchangerACreatedOrderRemote.mapToCreatedOrder(attempt: ExchangerAOrderLocal, payChain: Chain): ExternalSwapOrder.Created {
    val addressesMatch = payoutAddress.matchesOrderAddress(attempt.payoutAddress) && refundAddress.matchesOrderAddress(attempt.refundAddress)
    return when {
        mapRemoteOrderStateToLocal(state) != State.AWAITING_DEPOSIT -> ExternalSwapOrder.Blocked(orderId, ExternalSwapOrder.BlockReason.NOT_AWAITING_DEPOSIT)
        !addressesMatch -> ExternalSwapOrder.Blocked(orderId, ExternalSwapOrder.BlockReason.ADDRESS_MISMATCH)
        !payChain.isValidAddress(depositAddress) || (payChain.isEthereumBased && !depositAddress.isValidEvmDeposit()) ->
            ExternalSwapOrder.Blocked(orderId = orderId, reason = ExternalSwapOrder.BlockReason.INVALID_DEPOSIT_ADDRESS)
        else -> mapAwaitingDeposit(orderId, depositAddress, pollAfterSeconds, payAmount, receiveAmount)
    }
}

@Throws(IOException::class)
internal fun ExchangerAOrderStatusRemote.mapToCreatedOrder(order: ExchangerAOrderLocal, payAsset: Chain.Asset): ExternalSwapOrder.Created {
    val saved = requireNotNull(order.created)
    if (orderId != saved.orderId) throw IOException("Wrong exchange order in deposit status")
    val deposit = requireNotNull(saved.deposit)
    val receivedDeposit = payAmount.actual?.let { parseExchangerAAmount(it, payAsset, "payAmount.actual", allowZero = true).isPositive() }

    if (state == "unknown") throw IOException("Cannot confirm that the exchange order still accepts a deposit")
    if (mapRemoteOrderStateToLocal(state) != State.AWAITING_DEPOSIT || !depositTxHash.isNullOrBlank() || receivedDeposit == true) {
        return ExternalSwapOrder.Blocked(orderId, ExternalSwapOrder.BlockReason.NOT_AWAITING_DEPOSIT)
    }
    if (depositAddress == null || payoutAddress == null || refundAddress == null || payAmount.expected == null || receiveAmount.expected == null) {
        throw IOException("Missing deposit details in exchange order status")
    }
    if (payAsset.usesEvmTransfers() && !deposit.depositAddress.isValidEvmDeposit()) {
        return ExternalSwapOrder.Blocked(orderId = orderId, reason = ExternalSwapOrder.BlockReason.INVALID_DEPOSIT_ADDRESS)
    }
    val addressesMatch = depositAddress.matchesOrderAddress(deposit.depositAddress) &&
        payoutAddress.matchesOrderAddress(order.payoutAddress) && refundAddress.matchesOrderAddress(order.refundAddress)
    if (!addressesMatch) {
        return ExternalSwapOrder.Blocked(orderId, ExternalSwapOrder.BlockReason.ADDRESS_MISMATCH)
    }

    return mapAwaitingDeposit(saved.orderId, deposit.depositAddress, deposit.pollAfterSeconds, payAmount.expected, receiveAmount.expected)
}

internal fun ExchangerAOrderLocal.toDomain(): ExternalSwapOrder {
    val order = created ?: return ExternalSwapOrder.CreationPending
    if (order.blockReason != null) return order.toDomain()
    if (isSimulatedOrderId(order.orderId)) return ExternalSwapOrder.Simulated
    val savedSubmission = submission ?: return order.toDomain()

    return when (savedSubmission.state) {
        Submission.State.CANCELLED -> order.toDomain()
        Submission.State.SIGNING -> when (val deposit = order.toDomain()) {
            is ExternalSwapOrder.AwaitingDeposit -> ExternalSwapOrder.Signing(deposit, savedSubmission.signingOwner)
            is ExternalSwapOrder.Blocked, is ExternalSwapOrder.OutsideSwapLimits -> deposit
        }
        Submission.State.BROADCASTING -> ExternalSwapOrder.SubmissionUnknown
        Submission.State.SUBMITTED -> ExternalSwapOrder.Submitted
        Submission.State.REJECTED -> ExternalSwapOrder.Rejected
    }
}

internal fun Created.toDomain(): ExternalSwapOrder.Created {
    return when (blockReason) {
        null -> {
            val instructions = requireNotNull(deposit)
            val amounts = requireNotNull(amounts)
            mapAwaitingDeposit(orderId, instructions.depositAddress, instructions.pollAfterSeconds, amounts.payAmount, amounts.receiveAmount)
        }
        BlockReason.OUTSIDE_SWAP_LIMITS -> {
            val amounts = requireNotNull(amounts)
            mapOrderAmounts(
                orderId,
                amounts.payAmount,
                amounts.receiveAmount,
            ) { pay, receive ->
                ExternalSwapOrder.OutsideSwapLimits(orderId, pay, receive)
            }
        }
        BlockReason.INCOMPLETE_RESPONSE -> ExternalSwapOrder.Blocked(orderId, ExternalSwapOrder.BlockReason.INCOMPLETE_RESPONSE)
        BlockReason.INVALID_DEPOSIT_ADDRESS -> ExternalSwapOrder.Blocked(orderId, ExternalSwapOrder.BlockReason.INVALID_DEPOSIT_ADDRESS)
        BlockReason.ADDRESS_MISMATCH -> ExternalSwapOrder.Blocked(orderId, ExternalSwapOrder.BlockReason.ADDRESS_MISMATCH)
        BlockReason.INVALID_AMOUNT -> ExternalSwapOrder.Blocked(orderId, ExternalSwapOrder.BlockReason.INVALID_AMOUNT)
        BlockReason.NOT_AWAITING_DEPOSIT -> ExternalSwapOrder.Blocked(orderId, ExternalSwapOrder.BlockReason.NOT_AWAITING_DEPOSIT)
    }
}

private fun mapAwaitingDeposit(
    orderId: String,
    depositAddress: String,
    pollAfterSeconds: Int,
    payAmount: String,
    receiveAmount: String,
): ExternalSwapOrder.Created {
    return mapOrderAmounts(
        orderId,
        payAmount,
        receiveAmount,
    ) { pay, receive ->
        ExternalSwapOrder.AwaitingDeposit(orderId, depositAddress, pay, receive, pollAfterSeconds)
    }
}

private inline fun mapOrderAmounts(
    orderId: String,
    payAmount: String,
    receiveAmount: String,
    createOrder: (BigDecimal, BigDecimal) -> ExternalSwapOrder.Created,
): ExternalSwapOrder.Created {
    val pay = payAmount.toBigDecimalOrNull()
    val receive = receiveAmount.toBigDecimalOrNull()
    if (pay == null || receive == null || !pay.isPositive || !receive.isPositive) {
        return ExternalSwapOrder.Blocked(orderId, ExternalSwapOrder.BlockReason.INVALID_AMOUNT)
    }
    return createOrder(pay, receive)
}

internal fun ExternalSwapOrder.Created.toLocal(): Created {
    return when (this) {
        is ExternalSwapOrder.AwaitingDeposit -> Created(
            orderId,
            deposit = Deposit(pollAfterSeconds, depositAddress),
            amounts = Amounts(payAmount.toString(), receiveAmount.toString()),
        )
        is ExternalSwapOrder.OutsideSwapLimits -> Created(
            orderId,
            deposit = null,
            blockReason = BlockReason.OUTSIDE_SWAP_LIMITS,
            amounts = Amounts(payAmount.toString(), receiveAmount.toString()),
        )
        is ExternalSwapOrder.Blocked -> {
            val blockReason = when (reason) {
                ExternalSwapOrder.BlockReason.INCOMPLETE_RESPONSE -> BlockReason.INCOMPLETE_RESPONSE
                ExternalSwapOrder.BlockReason.INVALID_DEPOSIT_ADDRESS -> BlockReason.INVALID_DEPOSIT_ADDRESS
                ExternalSwapOrder.BlockReason.ADDRESS_MISMATCH -> BlockReason.ADDRESS_MISMATCH
                ExternalSwapOrder.BlockReason.INVALID_AMOUNT -> BlockReason.INVALID_AMOUNT
                ExternalSwapOrder.BlockReason.NOT_AWAITING_DEPOSIT -> BlockReason.NOT_AWAITING_DEPOSIT
            }
            Created(orderId, deposit = null, blockReason = blockReason)
        }
    }
}
