package io.novafoundation.nova.feature_swap_impl.domain.interactor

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
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecutionTracker
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrderInteractor
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrderState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Deposit
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapSession
import io.novafoundation.nova.feature_swap_impl.domain.swap.WatchOnlySwapOrderException
import io.novafoundation.nova.feature_swap_impl.domain.swap.reviewedSwapLimit
import io.novafoundation.nova.runtime.repository.ChainStateRepository
import io.novafoundation.nova.runtime.repository.expectedBlockTime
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
    private val executionTracker: ExternalSwapExecutionTracker,
    private val continuationInteractor: SwapContinuationInteractor,
    private val chainStateRepository: ChainStateRepository,
) {

    fun restoreProgress(metaAccountId: Long, visible: Flow<Boolean>): Flow<SwapExecutionProgress> = flow {
        val order = orderState(metaAccountId).first()
        emitOrderProgress(metaAccountId, order, visible, recovering = true)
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
        val credit = continuationInteractor.remainingCredit(id) ?: return SwapExecutionProgress.RestoreCheckpoint
        return Remaining(id = id, credit = credit, reason = error.remainingReason())
    }

    @Throws(
        WatchOnlySwapOrderException::class,
        DelayedSwapDepositException::class,
        SwapRegionUnavailableException::class,
        SigningCancelledException::class,
        RpcException::class,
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
                fee = payload.fee.initialSubmissionFee
            )
        }.getOrElse { error ->
            if (error.isDepositRestriction()) throw error

            // A lost response can leave a signed deposit. Resume the saved attempt without sending it again.
            val saved = orderState(payload.metaAccountId).first()
            if (saved == ExternalSwapOrderState.NotStarted) throw error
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
            val credit = continuationInteractor.remainingCredit(id)
            if (credit != null) {
                val reason = if (order == ExternalSwapOrderState.CreationPending) Remaining.Reason.CREATION_UNKNOWN else Remaining.Reason.REVIEW
                emit(Remaining(id = id, credit = credit, reason = reason))
                return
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

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeOrderWhileVisible(key: OrderAttemptKey, visible: Flow<Boolean>): Flow<SwapExecutionProgress> {
        return visible.distinctUntilChanged().flatMapLatest { active ->
            if (!active) return@flatMapLatest emptyFlow()

            executionTracker.observeVisible(key).transformLatest { order ->
                emitOrderUpdate(order)
            }
        }
    }

    private suspend fun FlowCollector<SwapExecutionProgress>.emitOrderUpdate(order: ExternalSwapExecution?) {
        if (order == null) {
            emit(SwapExecutionProgress.OrderMissing)
            return
        }

        emit(SwapExecutionProgress.Order(execution = order))
        if (order.isSimulated || order.status != ExternalSwapExecution.Status.AWAITING_DEPOSIT) return

        val estimate = runCatchingCancellable {
            chainStateRepository.expectedBlockTime(order.payAsset.chainId).inWholeMilliseconds
        }.getOrElse { error ->
            Log.w("Swaps", "Deposit time estimate unavailable", error)
            return
        }
        emit(SwapExecutionProgress.Order(execution = order, estimatedDepositMillis = estimate))
    }
}

// Keep a single submission alive while the persisted hash already permits tracking and closing the screen.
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
    ExternalSwapOrderState.NotStarted, ExternalSwapOrderState.CreationPending, ExternalSwapOrderState.Created -> true
    ExternalSwapOrderState.Simulated, ExternalSwapOrderState.DepositSigning, ExternalSwapOrderState.DepositBlocked, ExternalSwapOrderState.DepositRejected,
    ExternalSwapOrderState.DepositSubmissionUnknown, ExternalSwapOrderState.DepositSubmitted, is ExternalSwapOrderState.OutsideSwapLimits -> false
}

private fun Throwable.remainingReason(): Remaining.Reason = when (this) {
    is SwapRegionUnavailableException -> Remaining.Reason.REGION
    is QuoteProviderException.DepositLimit.BelowMinimum -> Remaining.Reason.BELOW_MINIMUM
    is QuoteProviderException.DepositLimit.AboveMaximum -> Remaining.Reason.ABOVE_MAXIMUM
    else -> Remaining.Reason.UNAVAILABLE
}
