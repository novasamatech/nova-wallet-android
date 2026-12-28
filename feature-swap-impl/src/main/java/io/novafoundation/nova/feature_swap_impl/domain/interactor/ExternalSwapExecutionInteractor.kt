package io.novafoundation.nova.feature_swap_impl.domain.interactor

import io.novafoundation.nova.runtime.ethereum.EvmRpcException
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.usesEvmTransfers
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapRemainingRoute
import android.util.Log
import io.novafoundation.nova.common.base.errors.SigningCancelledException
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapContinuationInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.swap.QuoteProviderException
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Remaining
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepReference
import io.novafoundation.nova.feature_swap_impl.domain.swap.DelayedSwapDepositException
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrderInteractor
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrderState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Deposit
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapSession
import io.novafoundation.nova.feature_swap_impl.domain.swap.estimatedDepositTime
import io.novafoundation.nova.feature_swap_impl.domain.swap.WatchOnlySwapOrderException
import io.novafoundation.nova.feature_swap_impl.domain.swap.reviewedSwapLimit
import io.novafoundation.nova.runtime.repository.ChainStateRepository
import io.novasama.substrate_sdk_android.wsrpc.exception.RpcException
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest

internal class ExternalSwapExecutionInteractor @Inject constructor(
    private val session: SwapSession,
    private val orderInteractor: ExternalSwapOrderInteractor,
    private val historyInteractor: SwapHistoryInteractor,
    private val continuationInteractor: SwapContinuationInteractor,
    private val chainStateRepository: ChainStateRepository,
) {

    fun restoreProgress(metaAccountId: Long, visible: Flow<Boolean>): Flow<SwapExecutionProgress> = flow {
        val order = orderState(metaAccountId).first()
        if (order == ExternalSwapOrderState.NotStarted) {
            emitAll(observeUnstartedOrderWhileVisible(metaAccountId, visible))
        } else {
            emitOrderProgress(metaAccountId, order, visible, recovering = true)
        }
    }

    fun executeDeposit(
        payload: SwapPayload,
        step: SwapStepReference,
        visible: Flow<Boolean>,
        afterPrefix: Boolean,
        limit: SwapLimit = payload.reviewedSwapLimit(),
    ): Flow<SwapExecutionProgress> = flow {
        // A signed order can be displayed while the one submission is still waiting for RPC.
        coroutineScope {
            val result = runCatchingCancellable {
                awaitDepositState(
                    observe = { orderState(payload.metaAccountId) },
                    submit = { submitDepositOrRecover(payload, step, limit) }
                )
            }
            val order = result.getOrElse { error ->
                if (!afterPrefix) throw error

                val id = SwapHistoryItemId(metaAccountId = payload.metaAccountId, swapId = session.swapId)
                emit(remainingProgress(id, error))
                return@coroutineScope
            }
            val recovering = afterPrefix || session.start is SwapSession.Start.Continue
            emitOrderProgress(payload.metaAccountId, order, visible, recovering)
        }
    }

    suspend fun remainingProgress(id: SwapHistoryItemId, error: Throwable): SwapExecutionProgress {
        return when (val route = continuationInteractor.remainingRoute(id)) {
            is SwapRemainingRoute.Available -> Remaining(route = route, reason = error.remainingReason())
            SwapRemainingRoute.Unavailable -> SwapExecutionProgress.RestoreCheckpoint
        }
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
    private suspend fun submitDepositOrRecover(
        payload: SwapPayload,
        step: SwapStepReference,
        limit: SwapLimit,
    ): ExternalSwapOrderState {
        val quote = payload.swapQuote
        return runCatchingCancellable {
            orderInteractor.submitDeposit(
                metaAccountId = payload.metaAccountId,
                step = step,
                attemptId = session.orderAttemptId,
                quote = quote,
                reviewedLimit = limit,
                fee = payload.fee.initialSubmissionFee.fee
            )
        }.getOrElse { error ->
            if (error.isDepositRestriction()) throw error

            // A lost response can leave a signed deposit. Resume the saved attempt without sending it again.
            val saved = orderState(payload.metaAccountId).first()
            if (saved == ExternalSwapOrderState.NotStarted) throw error
            if (saved == ExternalSwapOrderState.Created && quote.assetIn.usesEvmTransfers()) {
                return ExternalSwapOrderState.ReviewDeposit
            }
            saved
        }
    }

    private fun orderState(metaAccountId: Long): Flow<ExternalSwapOrderState> {
        return orderInteractor.observeState(metaAccountId, session.orderAttemptId)
    }

    private suspend fun FlowCollector<SwapExecutionProgress>.emitOrderProgress(
        metaAccountId: Long,
        order: ExternalSwapOrderState,
        visible: Flow<Boolean>,
        recovering: Boolean,
    ) {
        if (recovering && order.needsReview()) {
            val id = SwapHistoryItemId(metaAccountId = metaAccountId, swapId = session.swapId)
            when (val route = continuationInteractor.remainingRoute(id)) {
                is SwapRemainingRoute.Available -> {
                    val reason = if (order == ExternalSwapOrderState.CreationPending) Remaining.Reason.CREATION_UNKNOWN else Remaining.Reason.REVIEW
                    emit(Remaining(route = route, reason = reason))
                    return
                }
                SwapRemainingRoute.Unavailable -> Unit
            }
        }
        when (order) {
            ExternalSwapOrderState.NotStarted -> emit(SwapExecutionProgress.RestoreCheckpoint)
            ExternalSwapOrderState.CreationPending -> emit(reviewOrder(metaAccountId, SwapExecutionProgress.ReviewOrder.Reason.CREATION_UNKNOWN))
            ExternalSwapOrderState.Created -> {
                if (session.start is SwapSession.Start.Continue) {
                    emit(reviewOrder(metaAccountId, SwapExecutionProgress.ReviewOrder.Reason.UNPAID))
                } else {
                    emit(Deposit.AWAITING_CONFIRMATION)
                }
            }
            ExternalSwapOrderState.ReviewDeposit -> emit(reviewOrder(metaAccountId, SwapExecutionProgress.ReviewOrder.Reason.UNPAID))
            ExternalSwapOrderState.DepositBlocked -> emit(Deposit.BLOCKED)
            is ExternalSwapOrderState.OutsideSwapLimits -> emit(
                SwapExecutionProgress.OutsideLimits(payAmount = order.payAmount, receiveAmount = order.receiveAmount)
            )
            ExternalSwapOrderState.DepositSigning -> {
                emit(Deposit.SIGNING)
                val afterSigning = orderState(metaAccountId).first { it != ExternalSwapOrderState.DepositSigning }
                emitOrderProgress(metaAccountId, afterSigning, visible, recovering)
            }
            ExternalSwapOrderState.Simulated,
            ExternalSwapOrderState.DepositSubmissionUnknown,
            ExternalSwapOrderState.DepositSubmitted,
            ExternalSwapOrderState.DepositRejected -> {
                val key = OrderAttemptKey(metaAccountId = metaAccountId, attemptId = session.orderAttemptId)
                emitAll(observeOrderWhileVisible(key, visible))
            }
        }
    }

    private fun reviewOrder(metaAccountId: Long, reason: SwapExecutionProgress.ReviewOrder.Reason): SwapExecutionProgress.ReviewOrder {
        val id = SwapHistoryItemId(metaAccountId = metaAccountId, swapId = session.swapId)
        return SwapExecutionProgress.ReviewOrder(id = id, reason = reason)
    }

    private fun observeUnstartedOrderWhileVisible(metaAccountId: Long, visible: Flow<Boolean>): Flow<SwapExecutionProgress> {
        val key = OrderAttemptKey(metaAccountId = metaAccountId, attemptId = session.orderAttemptId)
        return observeHistoryWhileVisible(
            metaAccountId = metaAccountId,
            visible = visible
        ) { record ->
            if (!record.matchesRestoredAttempt(key)) {
                emit(SwapExecutionProgress.OrderMissing)
                return@observeHistoryWhileVisible
            }
            when (val route = continuationInteractor.remainingRoute(record)) {
                is SwapRemainingRoute.Available -> {
                    val pending = record.latestOrderAttempt?.state == ExternalSwapHistoryState.CreationPending
                    val reason = if (pending) Remaining.Reason.CREATION_UNKNOWN else Remaining.Reason.REVIEW
                    emit(Remaining(route = route, reason = reason))
                }
                SwapRemainingRoute.Unavailable -> {
                    if (record.externalExecution != null) {
                        emitOrderUpdate(record)
                    } else {
                        emit(record.restoredOnChainProgress())
                    }
                }
            }
        }
    }

    private fun SwapHistoryRecord.matchesRestoredAttempt(key: OrderAttemptKey): Boolean {
        val attempt = latestOrderAttempt ?: return true
        if (attempt.key == key) return true
        val start = session.start as? SwapSession.Start.Continue ?: return false
        val interrupted = start.order as? SwapSession.Order.Interrupted ?: return false
        return attempt.key == key.copy(attemptId = interrupted.previousAttemptId) && attempt.state == ExternalSwapHistoryState.CreationPending
    }

    private fun SwapHistoryRecord.restoredOnChainProgress(): SwapExecutionProgress {
        val firstStep = when (val start = session.start) {
            SwapSession.Start.New -> 0
            is SwapSession.Start.Continue -> start.firstStep
        }
        if (firstStep !in steps.indices) return SwapExecutionProgress.RestoreCheckpoint
        if (steps.take(firstStep).any { it.status != SwapHistoryRecord.Status.COMPLETED }) return SwapExecutionProgress.RestoreCheckpoint

        for (index in firstStep..steps.lastIndex) {
            val step = steps[index] as? SwapHistoryStep.OnChain ?: return SwapExecutionProgress.RestoreCheckpoint
            val execution = step.execution ?: return SwapExecutionProgress.RestoreCheckpoint
            if (execution.signedHash == null || execution.chainId != step.assetIn.id.chainId) return SwapExecutionProgress.RestoreCheckpoint
            val localIndex = index - firstStep
            when (execution.state) {
                SwapStepExecution.State.Failed -> return SwapExecutionProgress.Recovered.Rejected(stepIndex = localIndex, execution = execution)
                SwapStepExecution.State.DeliveryFailed -> return SwapExecutionProgress.Recovered.DeliveryFailed(stepIndex = localIndex, execution = execution)
                is SwapStepExecution.State.Completed -> {
                    if (index == steps.lastIndex) return SwapExecutionProgress.Recovered.Completed(stepIndex = localIndex, execution = execution)
                }
                SwapStepExecution.State.Signing, SwapStepExecution.State.NotSubmitted, SwapStepExecution.State.SubmissionUnknown,
                SwapStepExecution.State.AwaitingExecution, SwapStepExecution.State.OriginExecuted -> return SwapExecutionProgress.RestoreCheckpoint
            }
        }
        return SwapExecutionProgress.RestoreCheckpoint
    }

    private fun observeOrderWhileVisible(key: OrderAttemptKey, visible: Flow<Boolean>): Flow<SwapExecutionProgress> {
        return observeHistoryWhileVisible(
            metaAccountId = key.metaAccountId,
            visible = visible
        ) { record ->
            if (record.latestOrderAttempt?.key == key && record.externalExecution != null) {
                emitOrderUpdate(record)
            } else {
                emit(SwapExecutionProgress.OrderMissing)
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeHistoryWhileVisible(
        metaAccountId: Long,
        visible: Flow<Boolean>,
        onRecord: suspend FlowCollector<SwapExecutionProgress>.(SwapHistoryRecord) -> Unit,
    ): Flow<SwapExecutionProgress> {
        val id = SwapHistoryItemId(metaAccountId = metaAccountId, swapId = session.swapId)
        return visible.distinctUntilChanged().flatMapLatest { active ->
            if (!active) return@flatMapLatest emptyFlow()

            historyInteractor.observeDetails(metaAccountId, session.swapId).transformLatest { record ->
                if (record == null || record.id != id) {
                    emit(SwapExecutionProgress.OrderMissing)
                } else {
                    onRecord(record)
                }
            }
        }
    }

    private suspend fun FlowCollector<SwapExecutionProgress>.emitOrderUpdate(record: SwapHistoryRecord) {
        val progress = SwapExecutionProgress.Order(record = record)
        val order = progress.execution
        emit(progress)
        if (order.isSimulated || record.needsTrackingRecovery || order.progressStatus != ExternalSwapExecution.Status.AWAITING_DEPOSIT) return

        val estimate = chainStateRepository.estimatedDepositTime(order.payAsset.chainId) ?: return
        emit(SwapExecutionProgress.Order(record = record, estimatedDepositMillis = estimate.inWholeMilliseconds))
    }
}

// Keep a single submission alive while the persisted hash already permits tracking.
internal suspend fun CoroutineScope.awaitDepositState(
    observe: () -> Flow<ExternalSwapOrderState>,
    submit: suspend () -> ExternalSwapOrderState,
): ExternalSwapOrderState {
    val submission = async(start = CoroutineStart.UNDISPATCHED) { runCatchingCancellable { submit() } }
    if (submission.isCompleted) return submission.await().getOrThrow()

    val signed = async {
        runCatchingCancellable {
            observe().first {
                it == ExternalSwapOrderState.DepositSubmissionUnknown || it == ExternalSwapOrderState.DepositSubmitted ||
                    it == ExternalSwapOrderState.DepositRejected
            }
        }.getOrElse { error ->
            Log.w("Swaps", "Could not observe the deposit during submission", error)
            awaitCancellation()
        }
    }
    return try {
        select {
            submission.onAwait { it.getOrThrow() }
            signed.onAwait { it }
        }
    } finally {
        signed.cancel()
    }
}

private fun ExternalSwapOrderState.needsReview(): Boolean = when (this) {
    ExternalSwapOrderState.NotStarted, ExternalSwapOrderState.CreationPending, ExternalSwapOrderState.Created, ExternalSwapOrderState.ReviewDeposit -> true
    ExternalSwapOrderState.Simulated, ExternalSwapOrderState.DepositSigning, ExternalSwapOrderState.DepositBlocked, ExternalSwapOrderState.DepositRejected,
    ExternalSwapOrderState.DepositSubmissionUnknown, ExternalSwapOrderState.DepositSubmitted, is ExternalSwapOrderState.OutsideSwapLimits -> false
}

private fun Throwable.remainingReason(): Remaining.Reason = when (this) {
    is SwapRegionUnavailableException -> Remaining.Reason.REGION
    is QuoteProviderException.DepositLimit.BelowMinimum -> Remaining.Reason.BELOW_MINIMUM
    is QuoteProviderException.DepositLimit.AboveMaximum -> Remaining.Reason.ABOVE_MAXIMUM
    else -> Remaining.Reason.UNAVAILABLE
}
