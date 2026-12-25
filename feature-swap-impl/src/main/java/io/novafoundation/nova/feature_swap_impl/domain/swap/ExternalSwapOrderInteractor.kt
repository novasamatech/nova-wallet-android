package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.runtime.ethereum.EvmRpcException
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.usesEvmTransfers
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.common.data.storage.DebugSettings
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.requireCurrentMode
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.isSimulatedOrderId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepReference
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import android.util.Log
import io.novafoundation.nova.common.base.errors.SigningCancelledException
import io.novafoundation.nova.common.di.scope.FeatureScope
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.LightMetaAccount
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.domain.model.requireAddressIn
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.acceptsAmounts
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.feature_swap_impl.data.SwapTermsPreferences
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderRepository
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.feature_wallet_api.domain.model.decimalAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.planksFromAmount
import io.novafoundation.nova.feature_wallet_api.domain.validation.context.AssetsValidationContext
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novasama.substrate_sdk_android.wsrpc.exception.RpcException
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

@FeatureScope
class ExternalSwapOrderInteractor @Inject constructor(
    private val accountRepository: AccountRepository,
    private val chainRegistry: ChainRegistry,
    private val orderRepository: ExchangerAOrderRepository,
    private val depositSender: ExternalSwapDepositSender,
    private val assetsValidationContextFactory: AssetsValidationContext.Factory,
    private val termsPreferences: SwapTermsPreferences,
    private val orderSessions: SwapOrderSessions,
    private val debugSettings: DebugSettings,
    private val orderAnalytics: ExternalSwapOrderAnalytics,
) {

    fun observeState(metaAccountId: Long, attemptId: OrderAttemptId): Flow<ExternalSwapOrderState> {
        val attemptKey = OrderAttemptKey(metaAccountId, attemptId)
        val signingOwner = orderSessions.observeOwner(attemptKey)
        return orderRepository.observe(attemptKey)
            .combine(signingOwner) { order, owner -> order?.recoverAbandonedSigning(owner).toOrderState() }
            .distinctUntilChanged()
    }

    @Throws(
        WatchOnlySwapOrderException::class,
        DelayedSwapDepositException::class,
        SwapRegionUnavailableException::class,
        SigningCancelledException::class,
        RpcException::class,
        EvmRpcException::class,
        IOException::class,
        IllegalStateException::class,
    )
    suspend fun submitDeposit(
        metaAccountId: Long,
        step: SwapStepReference,
        attemptId: OrderAttemptId,
        quote: SwapQuote,
        reviewedLimit: SwapLimit,
        fee: SubmissionFee,
    ): ExternalSwapOrderState {
        val edge = quote.quotedPath.path.singleOrNull()?.edge
        require(edge?.exchangeType == SwapExchangeType.EXCHANGER_A && edge.from == quote.assetIn.fullId && edge.to == quote.assetOut.fullId) {
            "Expected a direct external exchange for the reviewed pair"
        }

        debugSettings.requireCurrentMode(quote)
        val payChain = chainRegistry.getChain(quote.assetIn.chainId)
        val receiveChain = chainRegistry.getChain(quote.assetOut.chainId)
        val wallet = accountRepository.getMetaAccount(metaAccountId)
        if (wallet.type == LightMetaAccount.Type.WATCH_ONLY) throw WatchOnlySwapOrderException()

        require(!quote.assetIn.usesEvmTransfers() || fee is EvmFee)
        depositSender.requireImmediate(wallet)
        require(fee.asset.chainId == payChain.id && fee.submissionOrigin.executingAccount.contentEquals(wallet.accountIdIn(payChain)))
        val assets = assetsValidationContextFactory.create(metaAccountId)
        val minimumReceive = assets.getExistentialDeposit(quote.assetOut.fullId) - assets.getAsset(quote.assetOut).balanceCountedTowardsEDInPlanks

        val refundAddress = wallet.requireAddressIn(payChain)
        val payoutAddress = wallet.requireAddressIn(receiveChain)
        val attemptKey = OrderAttemptKey(metaAccountId, attemptId)
        val signingOwner = UUID.randomUUID().toString()
        if (!orderSessions.acquire(attemptKey, signingOwner)) return observeState(metaAccountId, attemptId).first()
        try {
            val attempt = orderRepository.reserveAttempt(attemptKey, step, quote, refundAddress, payoutAddress)
            val order = when (val saved = attempt.recoverAbandonedSigning(signingOwner)) {
                ExternalSwapOrder.CreationPending -> createOrder(attemptKey, step.swapId, quote, reviewedLimit, minimumReceive, payChain)
                is ExternalSwapOrder.AwaitingDeposit -> {
                    check(quote.simulation == ChangeNowSimulation.DISABLED)
                    refreshOrder(attemptKey, quote, reviewedLimit, minimumReceive)
                }
                is ExternalSwapOrder.Blocked, is ExternalSwapOrder.OutsideSwapLimits, is ExternalSwapOrder.Signing,
                ExternalSwapOrder.Simulated, ExternalSwapOrder.SubmissionUnknown, ExternalSwapOrder.Submitted,
                ExternalSwapOrder.Rejected -> return saved.toOrderState()
            }
            currentCoroutineContext().ensureActive()
            return when (order) {
                is ExternalSwapOrder.AwaitingDeposit -> {
                    if (isSimulatedOrderId(order.orderId)) return ExternalSwapOrderState.Simulated
                    check(quote.simulation == ChangeNowSimulation.DISABLED)
                    debugSettings.requireCurrentMode(quote)
                    val signingAddress = payChain.addressOf(fee.submissionOrigin.signingAccount)
                    orderRepository.markSigning(attemptKey, signingOwner, quote, reviewedLimit, fee, signingAddress)
                    signAndSubmitDeposit(attemptKey, step.swapId, order.depositAddress, wallet, payChain, quote, fee) {
                        orderRepository.orderStatus(attemptKey, quote.assetIn).checkAmounts(quote, reviewedLimit, minimumReceive)
                    }
                }
                is ExternalSwapOrder.Blocked, is ExternalSwapOrder.OutsideSwapLimits -> order.toOrderState()
            }
        } finally {
            orderSessions.release(attemptKey, signingOwner)
        }
    }

    @Throws(IllegalStateException::class, IOException::class, SwapRegionUnavailableException::class)
    private suspend fun createOrder(
        key: OrderAttemptKey,
        swapId: String,
        quote: SwapQuote,
        limit: SwapLimit,
        minimumReceive: Balance,
        payChain: Chain,
    ): ExternalSwapOrder.Created {
        val order = runCatching {
            orderRepository.createAndSaveOrder(
                key = key,
                payChain = payChain,
                simulation = quote.simulation,
            ) { created ->
                created.checkAmounts(quote, limit, minimumReceive)
            }
        }.onFailure { failure ->
            if (failure is SwapRegionUnavailableException) {
                withContext(NonCancellable) { orderRepository.deletePendingAttempt(key) }
            }
            currentCoroutineContext().ensureActive()
        }.getOrThrow()
        withContext(NonCancellable) {
            when (order) {
                is ExternalSwapOrder.AwaitingDeposit -> {
                    if (!isSimulatedOrderId(order.orderId)) termsPreferences.markAccepted(SwapExchangeType.EXCHANGER_A)
                }
                is ExternalSwapOrder.Blocked, is ExternalSwapOrder.OutsideSwapLimits -> Unit
            }
            if (!isSimulatedOrderId(order.orderId)) orderAnalytics.orderCreated(key.metaAccountId, swapId)
        }
        return order
    }

    @Throws(IllegalStateException::class, IOException::class, SwapRegionUnavailableException::class)
    private suspend fun refreshOrder(
        key: OrderAttemptKey,
        quote: SwapQuote,
        limit: SwapLimit,
        minimumReceive: Balance,
    ): ExternalSwapOrder.Created {
        // The saved estimate may predate the user's latest review of this unpaid order.
        val checked = orderRepository.orderStatus(key, quote.assetIn).checkAmounts(quote, limit, minimumReceive)
        when (checked) {
            is ExternalSwapOrder.AwaitingDeposit -> Unit
            is ExternalSwapOrder.Blocked, is ExternalSwapOrder.OutsideSwapLimits -> orderRepository.saveCreatedOrder(key, checked)
        }
        return checked
    }

    private fun ExternalSwapOrder.Created.checkAmounts(quote: SwapQuote, limit: SwapLimit, minimumReceive: Balance): ExternalSwapOrder.Created {
        return when (this) {
            is ExternalSwapOrder.AwaitingDeposit -> {
                if (payAmount.compareTo(quote.amountIn.decimalAmount) != 0 || receiveAmount.stripTrailingZeros().scale() > quote.assetOut.precision.value) {
                    return ExternalSwapOrder.Blocked(orderId, ExternalSwapOrder.BlockReason.INVALID_AMOUNT)
                }
                val receive = quote.assetOut.planksFromAmount(receiveAmount)
                when {
                    receive < minimumReceive -> ExternalSwapOrder.Blocked(orderId, ExternalSwapOrder.BlockReason.INVALID_AMOUNT)
                    !limit.acceptsAmounts(quote.planksIn, receive) -> ExternalSwapOrder.OutsideSwapLimits(orderId, payAmount, receiveAmount)
                    else -> this
                }
            }
            is ExternalSwapOrder.Blocked, is ExternalSwapOrder.OutsideSwapLimits -> this
        }
    }

    @Throws(SigningCancelledException::class, RpcException::class, EvmRpcException::class, IOException::class, IllegalStateException::class)
    private suspend fun signAndSubmitDeposit(
        key: OrderAttemptKey,
        swapId: String,
        depositAddress: String,
        wallet: MetaAccount,
        payChain: Chain,
        quote: SwapQuote,
        fee: SubmissionFee,
        recheckOrder: suspend () -> ExternalSwapOrder.Created,
    ): ExternalSwapOrderState {
        var stage: DepositSubmissionStage = DepositSubmissionStage.Signing
        var closedWhileSigning: ExternalSwapOrder.Created? = null
        runCatching {
            currentCoroutineContext().ensureActive()
            val acceptedHash = depositSender.submit(
                wallet = wallet,
                chain = payChain,
                asset = quote.assetIn,
                depositAddress = depositAddress,
                amount = quote.planksIn,
                fee = fee,
                afterSigning = {
                    // The order can expire or change its amounts while the user approves the deposit.
                    when (val order = recheckOrder()) {
                        is ExternalSwapOrder.AwaitingDeposit -> Unit
                        is ExternalSwapOrder.Blocked, is ExternalSwapOrder.OutsideSwapLimits -> {
                            closedWhileSigning = order
                            error("The order stopped accepting the deposit during signing")
                        }
                    }
                },
            ) { signedHash ->
                currentCoroutineContext().ensureActive()
                require(signedHash.isNotBlank())
                withContext(NonCancellable) {
                    orderRepository.recordSignedHash(key, signedHash)
                    stage = DepositSubmissionStage.HashRecorded(signedHash)
                }
            }
            val signedHash = when (val currentStage = stage) {
                DepositSubmissionStage.Signing -> error("Submission returned before recording the signed hash")
                is DepositSubmissionStage.HashRecorded -> currentStage.hash
            }
            check(acceptedHash.equals(signedHash, ignoreCase = true)) { "Node returned a different deposit hash" }
            withContext(NonCancellable) {
                orderRepository.markSubmitted(key)
                orderAnalytics.depositSent(key.metaAccountId, swapId)
            }
        }.getOrElse { failure ->
            if (failure !is Exception) throw failure
            // Room can still roll back after the callback returns. Only a durable hash prevents retry.
            val recorded = withContext(NonCancellable) {
                runCatching {
                    val hasHash = stage is DepositSubmissionStage.HashRecorded && orderRepository.getExecution(key)?.signedHash != null
                    if (!hasHash) orderRepository.cancelSigning(key)
                    hasHash
                }.getOrElse { recoveryFailure ->
                    if (recoveryFailure !is Exception) throw recoveryFailure
                    failure.addSuppressed(recoveryFailure)
                    stage is DepositSubmissionStage.HashRecorded
                }
            }
            val closedOrder = closedWhileSigning
            if (!recorded && closedOrder != null) {
                withContext(NonCancellable) { orderRepository.saveCreatedOrder(key, closedOrder) }
                return closedOrder.toOrderState()
            }
            if (!recorded) throw failure
            if (failure is CancellationException) throw failure
            Log.w("Swaps", "External deposit submission outcome requires tracking (${failure.javaClass.simpleName})")
        }

        // Reconciliation may have confirmed or rejected the hash while submission was in flight.
        return runCatching {
            orderRepository.observe(key).first().toOrderState()
        }.getOrElse { failure ->
            if (failure !is Exception || failure is CancellationException) throw failure
            Log.w("Swaps", "Could not read the recorded external deposit outcome (${failure.javaClass.simpleName})")
            ExternalSwapOrderState.DepositSubmissionUnknown
        }
    }

    private fun ExternalSwapOrder.recoverAbandonedSigning(activeOwner: String?): ExternalSwapOrder = when (this) {
        is ExternalSwapOrder.Signing -> if (owner == activeOwner) this else order
        else -> this
    }

    private fun ExternalSwapOrder?.toOrderState(): ExternalSwapOrderState = when (this) {
        null -> ExternalSwapOrderState.NotStarted
        ExternalSwapOrder.CreationPending -> ExternalSwapOrderState.CreationPending
        ExternalSwapOrder.Simulated -> ExternalSwapOrderState.Simulated
        is ExternalSwapOrder.AwaitingDeposit -> ExternalSwapOrderState.Created
        is ExternalSwapOrder.Blocked -> ExternalSwapOrderState.DepositBlocked
        is ExternalSwapOrder.OutsideSwapLimits -> ExternalSwapOrderState.OutsideSwapLimits(payAmount, receiveAmount)
        is ExternalSwapOrder.Signing -> ExternalSwapOrderState.DepositSigning
        ExternalSwapOrder.SubmissionUnknown -> ExternalSwapOrderState.DepositSubmissionUnknown
        ExternalSwapOrder.Submitted -> ExternalSwapOrderState.DepositSubmitted
        ExternalSwapOrder.Rejected -> ExternalSwapOrderState.DepositRejected
    }

    private sealed interface DepositSubmissionStage {

        data object Signing : DepositSubmissionStage

        data class HashRecorded(val hash: String) : DepositSubmissionStage
    }
}
