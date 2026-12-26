package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue.ExchangerAGraphEdge
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.common.di.scope.FeatureScope
import io.novafoundation.nova.common.utils.formatting.toStripTrailingZerosString
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.core_db.dao.ExchangerAOrderDao
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderWithStatus
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepReference
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.ReviewedDeposit
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.SpecifiedSide
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.Submission
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal.State
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAAmountConstraints
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.data.SwapSource
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrder
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_swap_impl.domain.swap.SettledExternalOrder
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.ShowReceivedAssetUseCase
import io.novafoundation.nova.feature_wallet_api.domain.model.decimalAmount
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapOrderSessions
import kotlinx.coroutines.flow.map

@FeatureScope
class ExchangerAOrderRepository @Inject constructor(
    private val source: ExchangerASource,
    private val orderKeyCipher: ExchangerAOrderKeyCipher,
    private val orderDao: ExchangerAOrderDao,
    private val amountConstraints: ExchangerAAmountConstraints,
    private val showReceivedAssetUseCase: ShowReceivedAssetUseCase,
    private val swapSource: SwapSource,
    private val orderSessions: SwapOrderSessions,
) {

    fun observe(key: OrderAttemptKey): Flow<ExternalSwapOrder?> =
        orderDao.observeWithStatus(key.metaAccountId, key.attemptId.value).map { it?.toReviewOrder() }

    fun observeExecution(key: OrderAttemptKey): Flow<ExternalSwapExecution?> =
        orderDao.observeWithStatus(key.metaAccountId, key.attemptId.value).map { it?.toExecution() }

    fun observeHistoryState(key: OrderAttemptKey): Flow<ExternalSwapHistoryState?> =
        orderDao.observeWithStatus(key.metaAccountId, key.attemptId.value)
            .combine(orderSessions.observeOwner(key)) { saved, owner ->
                if (saved == null) return@combine null
                val execution = saved.toExecution()
                if (execution == null) {
                    return@combine if (owner == null) ExternalSwapHistoryState.CreationPending else ExternalSwapHistoryState.Creating
                }
                val signing = execution.depositState == ExternalSwapExecution.DepositState.Signing
                val abandoned = signing && saved.order.submission?.signingOwner != owner
                val current = when {
                    owner != null && execution.depositState == ExternalSwapExecution.DepositState.SubmissionUnknown ->
                        execution.copy(depositState = ExternalSwapExecution.DepositState.Submitting)
                    abandoned -> execution.copy(depositState = ExternalSwapExecution.DepositState.ReadyToSubmit)
                    owner != null && execution.depositState == ExternalSwapExecution.DepositState.ReadyToSubmit ->
                        execution.copy(depositState = ExternalSwapExecution.DepositState.Signing)
                    else -> execution
                }
                ExternalSwapHistoryState.Created(current)
            }

    suspend fun getExecution(key: OrderAttemptKey): ExternalSwapExecution? =
        orderDao.findWithStatus(key.metaAccountId, key.attemptId.value)?.toExecution()

    suspend fun getExecutionForTracking(key: OrderAttemptKey): ExternalSwapExecution? {
        val saved = orderDao.findWithStatus(key.metaAccountId, key.attemptId.value) ?: return null
        val created = saved.order.created ?: return null
        val execution = saved.toExecution() ?: return null
        val canQueryStatus = created.encryptedOrderKey != null && isValidExchangeOrderId(created.orderId)
        if (execution.status == ExternalSwapExecution.Status.DEPOSIT_BLOCKED && !canQueryStatus) return null

        return execution
    }

    suspend fun unfinishedOrderKeys(): List<OrderAttemptKey> =
        orderDao.unfinishedAttempts(finalProviderStates).map { OrderAttemptKey(it.metaId, OrderAttemptId.fromString(it.orderAttemptId)) }

    @Throws(IOException::class, IllegalArgumentException::class)
    suspend fun refreshExecution(key: OrderAttemptKey): SettledExternalOrder? = refreshStatus(key, ExternalSwapExecution::awaitsProviderResult)

    @Throws(IOException::class, IllegalArgumentException::class)
    suspend fun refreshMissingResult(key: OrderAttemptKey) {
        refreshStatus(key, ExternalSwapExecution::hasIncompleteResult)
    }

    @Throws(IOException::class, IllegalArgumentException::class)
    private suspend fun refreshStatus(key: OrderAttemptKey, canRefresh: (ExternalSwapExecution) -> Boolean): SettledExternalOrder? {
        val saved = orderDao.findWithStatus(key.metaAccountId, key.attemptId.value) ?: return null
        val execution = saved.toExecution() ?: return null
        if (!canRefresh(execution)) return null

        val simulation = if (execution.isSimulated) {
            swapSource.findOrderStep(key)?.route?.singleOrNull()?.simulationScenario ?: ChangeNowSimulation.DISABLED
        } else {
            ChangeNowSimulation.DISABLED
        }
        val response = fetchOrderStatus(saved.order, simulation)
        var settled: ExchangerAOrderWithStatus? = null
        orderDao.runInTransaction {
            settled = null
            val current = orderDao.findWithStatus(key.metaAccountId, key.attemptId.value) ?: return@runInTransaction
            val currentExecution = current.toExecution() ?: return@runInTransaction
            if (currentExecution.orderId != execution.orderId || !canRefresh(currentExecution)) return@runInTransaction
            val status = response.mapToStatus(current)
            if (status == current.status) return@runInTransaction

            orderDao.saveStatus(status)
            if (status.state in finalProviderStates && current.status?.state !in finalProviderStates && !currentExecution.isSimulated) {
                settled = ExchangerAOrderWithStatus(order = current.order, status = status)
            }
            if (currentExecution.awaitsProviderResult && status.state == State.COMPLETED && !currentExecution.isSimulated) {
                showReceivedAssetUseCase.onOwnFundsReceivedByWallet(key.metaAccountId, currentExecution.receiveAsset)
            }
        }
        return settled?.toSettledOrder(key)
    }

    private suspend fun ExchangerAOrderWithStatus.toSettledOrder(key: OrderAttemptKey): SettledExternalOrder? {
        val finalStatus = status ?: return null
        val result = when (finalStatus.state) {
            State.COMPLETED -> SettledExternalOrder.Result.COMPLETED
            State.REFUNDED -> SettledExternalOrder.Result.REFUNDED
            State.FAILED -> SettledExternalOrder.Result.FAILED
            State.EXPIRED -> SettledExternalOrder.Result.EXPIRED
            State.AWAITING_DEPOSIT, State.CONFIRMING, State.EXCHANGING, State.ON_HOLD, State.UNKNOWN -> return null
        }
        val swapId = swapSource.findOrderStep(key)?.swapId ?: return null
        val createdAt = finalStatus.createdAt ?: order.createdAt
        val finishedAt = finalStatus.updatedAt ?: System.currentTimeMillis()
        return SettledExternalOrder(
            swapId = swapId,
            result = result,
            depositSent = order.submission?.transactionHash != null || toExecution()?.hasProviderDeposit == true,
            durationMillis = createdAt?.let { (finishedAt - it).coerceAtLeast(0) },
        )
    }

    suspend fun confirmDeposit(key: OrderAttemptKey, signedHash: String) =
        orderDao.reconcileSubmission(key.metaAccountId, key.attemptId.value, signedHash, listOf(Submission.State.BROADCASTING), Submission.State.SUBMITTED)

    suspend fun rejectDeposit(key: OrderAttemptKey, signedHash: String) {
        val sentStates = listOf(Submission.State.BROADCASTING, Submission.State.SUBMITTED)
        orderDao.reconcileSubmission(key.metaAccountId, key.attemptId.value, signedHash, sentStates, Submission.State.REJECTED)
    }

    /** Reserves the exact reviewed request and rejects reuse with different amounts or addresses. */
    @Throws(IllegalStateException::class)
    suspend fun reserveAttempt(
        key: OrderAttemptKey,
        step: SwapStepReference,
        quote: SwapQuote,
        refundAddress: String,
        payoutAddress: String,
    ): ExternalSwapOrder {
        val edge = quote.quotedPath.path.single().edge
        check(edge is ExchangerAGraphEdge)
        val pair = edge.pair
        val attempt = ExchangerAOrderLocal(
            metaId = key.metaAccountId,
            orderAttemptId = key.attemptId.value,
            payChainId = quote.assetIn.chainId,
            payAssetId = quote.assetIn.id,
            receiveChainId = quote.assetOut.chainId,
            receiveAssetId = quote.assetOut.id,
            exchangerPayAssetId = pair.remoteAssetInId,
            exchangerReceiveAssetId = pair.remoteAssetOutId,
            payAmount = formatExchangerARequestAmount(quote.amountIn, amountConstraints),
            estimatedReceiveAmount = quote.amountOut.decimalAmount.toStripTrailingZerosString(),
            refundAddress = refundAddress,
            payoutAddress = payoutAddress,
        )
        if (step.order is SwapStepReference.Order.Existing) {
            val saved = checkNotNull(orderDao.findWithStatus(key.metaAccountId, key.attemptId.value))
            val existing = saved.order
            check(existing.created?.orderId == step.order.orderId)
            val reviewedRequest = attempt.copy(estimatedReceiveAmount = existing.estimatedReceiveAmount)
            check(existing.copy(created = null, reviewedDeposit = null, submission = null, createdAt = null) == reviewedRequest)
            return saved.toReviewOrder()
        }
        val inserted = swapSource.addExchangerAAttempt(attempt, step)
        if (inserted) return ExternalSwapOrder.CreationPending

        val saved = checkNotNull(orderDao.findWithStatus(key.metaAccountId, key.attemptId.value))
        val existing = saved.order
        if (existing.created != null) {
            check(existing.copy(created = null, reviewedDeposit = null, submission = null, createdAt = null) == attempt) {
                "The existing order belongs to different reviewed amounts or addresses"
            }
            return saved.toReviewOrder()
        }
        if (existing != attempt) orderDao.update(attempt)
        return ExternalSwapOrder.CreationPending
    }

    @Throws(IllegalStateException::class)
    suspend fun saveCreatedOrder(key: OrderAttemptKey, order: ExternalSwapOrder.Created) {
        persistCreatedOrder(key, order.toLocal())
    }

    @Throws(IllegalStateException::class)
    private suspend fun persistCreatedOrder(key: OrderAttemptKey, updated: ExchangerAOrderLocal.Created) {
        orderDao.runInTransaction {
            val saved = checkNotNull(orderDao.findWithStatus(key.metaAccountId, key.attemptId.value)) { "External swap attempt no longer exists" }
            val attempt = saved.order
            val createdAt = when {
                attempt.createdAt != null -> attempt.createdAt
                attempt.created != null -> saved.status?.createdAt ?: attempt.reviewedDeposit?.confirmedAt
                else -> System.currentTimeMillis()
            }
            check(attempt.submission?.transactionHash == null) { "A signed deposit cannot be replaced" }
            val previous = attempt.created
            check(previous == null || previous.orderId == updated.orderId)
            val created = updated.copy(
                encryptedOrderKey = updated.encryptedOrderKey ?: previous?.encryptedOrderKey,
                deposit = updated.deposit ?: previous?.deposit,
                amounts = updated.amounts ?: previous?.amounts
            )
            orderDao.update(attempt.copy(created = created, submission = null, createdAt = createdAt))
        }
    }

    suspend fun deletePendingAttempt(key: OrderAttemptKey) = orderDao.deletePendingAttempt(key.metaAccountId, key.attemptId.value)

    @Throws(IllegalStateException::class, IOException::class, SwapRegionUnavailableException::class)
    suspend fun createAndSaveOrder(
        key: OrderAttemptKey,
        payChain: Chain,
        simulation: ChangeNowSimulation,
        review: (ExternalSwapOrder.Created) -> ExternalSwapOrder.Created,
    ): ExternalSwapOrder.Created {
        val attempt = requireAttempt(key)
        // Preserve a known response even if the screen closes while creation is in flight.
        val response = runCatching { source.createOrder(attempt.toRequest(), simulation) }
            .getOrElse { failure ->
                if (failure !is ExchangerAIncompleteOrder) throw failure
                val blocked = ExternalSwapOrder.Blocked(orderId = failure.orderId, reason = ExternalSwapOrder.BlockReason.INCOMPLETE_RESPONSE)
                return saveNewOrder(key, blocked, failure.orderKey)
            }

        val order = review(response.mapToCreatedOrder(attempt, payChain))
        check(order.orderId == response.orderId)
        return saveNewOrder(key, order, response.orderKey)
    }

    @Throws(IOException::class, IllegalStateException::class)
    private suspend fun saveNewOrder(
        key: OrderAttemptKey,
        order: ExternalSwapOrder.Created,
        orderKey: String?,
    ): ExternalSwapOrder.Created = withContext(NonCancellable) {
        val encryptedOrderKey = orderKey?.let { orderKeyCipher.encrypt(order.orderId, it) }
        persistCreatedOrder(key, order.toLocal().copy(encryptedOrderKey = encryptedOrderKey))
        order
    }

    @Throws(IOException::class)
    private suspend fun fetchOrderStatus(attempt: ExchangerAOrderLocal, simulation: ChangeNowSimulation): ExchangerAOrderStatusRemote {
        val created = attempt.created ?: throw IOException("Missing exchange order")
        val encryptedOrderKey = created.encryptedOrderKey ?: throw IOException("Missing exchange order key")
        val orderKey = orderKeyCipher.decrypt(created.orderId, encryptedOrderKey)
        return runCatchingCancellable {
            source.orderStatus(orderId = created.orderId, orderKey = orderKey, simulation = simulation)
        }.getOrElse { failure ->
            if (failure is IllegalArgumentException) throw IOException("Invalid saved exchange order credentials", failure)
            throw failure
        }
    }

    @Throws(IOException::class, IllegalStateException::class, SwapRegionUnavailableException::class)
    suspend fun orderStatus(key: OrderAttemptKey, payAsset: Chain.Asset): ExternalSwapOrder.Created {
        val attempt = requireAttempt(key)
        source.requireRegionAccess()
        val response = fetchOrderStatus(attempt, ChangeNowSimulation.DISABLED)
        return response.mapToCreatedOrder(attempt, payAsset)
    }

    @Throws(IllegalStateException::class)
    suspend fun markSigning(
        key: OrderAttemptKey,
        signingOwner: String,
        quote: SwapQuote,
        reviewedLimit: SwapLimit,
        fee: SubmissionFee,
        signingAddress: String,
    ) {
        val (side, amountLimit) = when (reviewedLimit) {
            is SwapLimit.SpecifiedIn -> SpecifiedSide.PAY to reviewedLimit.amountOutMin
            is SwapLimit.SpecifiedOut -> SpecifiedSide.RECEIVE to reviewedLimit.amountInMax
        }
        val reviewed = ReviewedDeposit(
            specifiedSide = side,
            requestedAmount = quote.requestedAmount,
            amountLimit = amountLimit,
            feeAssetId = fee.asset.id,
            feeAmount = fee.amount,
            signingAddress = signingAddress,
            confirmedAt = System.currentTimeMillis(),
        )
        orderDao.runInTransaction {
            val saved = checkNotNull(orderDao.findWithStatus(key.metaAccountId, key.attemptId.value))
            when (saved.toReviewOrder()) {
                is ExternalSwapOrder.AwaitingDeposit, is ExternalSwapOrder.Signing -> Unit
                else -> error("The external order no longer accepts a deposit")
            }
            val attempt = saved.order
            checkNotNull(attempt.created?.encryptedOrderKey) { "Cannot sign a deposit without an order key" }
            check(quote.simulation == ChangeNowSimulation.DISABLED) {
                "Simulated orders cannot enter deposit signing"
            }
            val signing = Submission(Submission.State.SIGNING, signingOwner, (attempt.submission?.attempt ?: 0) + 1)
            orderDao.update(attempt.copy(reviewedDeposit = reviewed, submission = signing))
        }
    }

    @Throws(IllegalStateException::class)
    suspend fun recordSignedHash(key: OrderAttemptKey, signedHash: String) =
        orderDao.recordSignedHash(key.metaAccountId, key.attemptId.value, signedHash)

    @Throws(IllegalStateException::class)
    suspend fun markSubmitted(key: OrderAttemptKey) =
        orderDao.updateSubmissionState(key.metaAccountId, key.attemptId.value, Submission.State.SUBMITTED)

    @Throws(IllegalStateException::class)
    suspend fun cancelSigning(key: OrderAttemptKey) =
        orderDao.updateSubmissionState(key.metaAccountId, key.attemptId.value, Submission.State.CANCELLED)

    @Throws(IllegalStateException::class)
    private suspend fun requireAttempt(key: OrderAttemptKey): ExchangerAOrderLocal =
        checkNotNull(orderDao.find(key.metaAccountId, key.attemptId.value)) { "External swap attempt no longer exists" }

    private fun ExchangerAOrderLocal.toRequest() = ExchangerAOrderRequest(
        from = ExchangerAAssetReference(chainId = payChainId, assetId = exchangerPayAssetId),
        to = ExchangerAAssetReference(chainId = receiveChainId, assetId = exchangerReceiveAssetId),
        payAmount = payAmount,
        payoutAddress = payoutAddress,
        refundAddress = refundAddress,
    )
}
