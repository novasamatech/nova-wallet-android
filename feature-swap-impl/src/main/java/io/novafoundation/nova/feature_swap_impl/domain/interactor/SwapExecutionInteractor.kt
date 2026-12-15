package io.novafoundation.nova.feature_swap_impl.domain.interactor

import io.novafoundation.nova.common.data.storage.DebugSettings
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.requireCurrentMode
import android.util.Log
import io.novafoundation.nova.common.base.errors.SigningCancelledException
import io.novafoundation.nova.common.data.network.runtime.binding.DispatchError
import io.novafoundation.nova.common.di.scope.ScreenScope
import io.novafoundation.nova.common.utils.inBackground
import io.novafoundation.nova.common.utils.rethrowIfCancelled
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionObserver
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_api.domain.model.amountOutMin
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapContinuationInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.swap.QuoteProviderException
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Remaining
import io.novafoundation.nova.feature_swap_impl.domain.swap.endsWithSingleExternalExchange
import io.novafoundation.nova.common.utils.childScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.cancel
import io.novafoundation.nova.feature_swap_api.domain.model.SwapOperationSubmissionException
import io.novafoundation.nova.feature_swap_api.domain.model.SwapProgress
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapService
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationFailure
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationSystem
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapExecutionJournalFactory
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapPreparationInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepReference
import io.novafoundation.nova.feature_swap_impl.domain.swap.DelayedSwapDepositException
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecutionTracker
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrderInteractor
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrderState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Deposit
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Result as SwapResult
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Result.FailureStage
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapSession
import io.novafoundation.nova.feature_swap_impl.domain.swap.WatchOnlySwapOrderException
import io.novafoundation.nova.feature_swap_impl.domain.swap.reviewedSwapLimit
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainDeliveryFailedException
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.ShowReceivedAssetUseCase
import io.novafoundation.nova.runtime.repository.ChainStateRepository
import io.novafoundation.nova.runtime.repository.expectedBlockTime
import io.novasama.substrate_sdk_android.wsrpc.exception.RpcException
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.sync.Mutex

@ScreenScope
class SwapExecutionInteractor @Inject constructor(
    private val session: SwapSession,
    private val debugSettings: DebugSettings,
    private val swapService: SwapService,
    private val swapInteractor: SwapInteractor,
    private val preparationInteractor: SwapPreparationInteractor,
    private val continuationInteractor: SwapContinuationInteractor,
    private val executionJournalFactory: SwapExecutionJournalFactory,
    private val orderInteractor: ExternalSwapOrderInteractor,
    private val executionTracker: ExternalSwapExecutionTracker,
    private val chainStateRepository: ChainStateRepository,
    private val showReceivedAssetUseCase: ShowReceivedAssetUseCase,
) {

    private val executionLock = Mutex()

    fun validationSystem(metaAccountId: Long, acknowledged: Set<SwapValidationFailure>): SwapValidationSystem {
        return swapInteractor.validationSystem(metaAccountId, acknowledged, session.start)
    }

    fun requiresTracking(payload: SwapPayload): Boolean = payload.swapQuote.hasExternalStep || payload.fee.segments.size != 1

    @Throws(IllegalStateException::class)
    suspend fun executeSingleSwap(payload: SwapPayload): SwapResult {
        check(!requiresTracking(payload))

        return startSwap(payload, visible = emptyFlow())
            .inBackground()
            .filterIsInstance<SwapResult>()
            .single()
    }

    // Collect once per explicit start. Visibility only controls tracking an existing order.
    fun startSwap(payload: SwapPayload, visible: Flow<Boolean>): Flow<SwapExecutionProgress> = flow<SwapExecutionProgress> {
        withExecutionLock {
            requireSupportedRoute(payload)

            val route = prepareRoute(payload).getOrElse { error ->
                emit(SwapResult.Failed(error = error, stage = FailureStage.BEFORE_SUBMISSION))
                return@withExecutionLock
            }

            currentCoroutineContext().ensureActive()
            when (route) {
                Route.OnChain -> executeOnChainSwap(payload)
                is Route.Deposit -> executeDeposit(payload, route.step, visible, afterPrefix = false)
                is Route.Mixed -> executeMixedSwap(payload, route, visible)
            }
        }
    }.catch { error ->
        error.rethrowIfCancelled()
        emit(SwapResult.Failed(error = error, stage = error.failureStage()))
    }

    fun restoreProgress(metaAccountId: Long, visible: Flow<Boolean>): Flow<SwapExecutionProgress> = flow {
        val order = orderState(metaAccountId).first()
        emitOrderProgress(metaAccountId, order, visible, recovering = true)
    }

    @Throws(IllegalStateException::class)
    private inline fun withExecutionLock(block: () -> Unit) {
        // A second confirmation must never queue another submission behind the current one.
        check(executionLock.tryLock()) { "Swap execution already in progress" }
        try {
            block()
        } finally {
            executionLock.unlock()
        }
    }

    @Throws(IllegalArgumentException::class)
    private fun requireSupportedRoute(payload: SwapPayload) {
        val quote = payload.swapQuote
        if (!quote.hasExternalStep) return

        val path = quote.quotedPath.path
        require(quote.endsWithSingleExternalExchange())
        require((path.size == 1) == (payload.fee.segments.size == 1))
        val deposit = payload.fee.segments.last().operation
        require(deposit.assetIn == path.last().edge.from && deposit.assetOut == path.last().edge.to)
    }

    private suspend fun prepareRoute(payload: SwapPayload): Result<Route> = runCatchingCancellable {
        if (payload.swapQuote.hasExternalStep) debugSettings.requireCurrentMode(payload.swapQuote)
        val start = session.start
        val step = when (start) {
            SwapSession.Start.New -> {
                preparationInteractor.prepare(
                    swapId = session.swapId,
                    metaAccountId = payload.metaAccountId,
                    quote = payload.swapQuote,
                    fee = payload.fee,
                    slippage = payload.slippage
                )
                if (!payload.swapQuote.hasExternalStep) return@runCatchingCancellable Route.OnChain

                SwapStepReference(swapId = session.swapId, stepId = payload.fee.route.lastIndex.toString())
            }
            is SwapSession.Start.Continue -> continuationInteractor.checkReview(session, payload)
        }

        if (payload.fee.segments.size == 1) return@runCatchingCancellable Route.Deposit(step)
        check(swapService.isDeepSwapAllowed(payload.metaAccountId)) { "A mixed route requires immediate signing" }
        val firstStep = when (start) {
            SwapSession.Start.New -> 0
            is SwapSession.Start.Continue -> start.firstStep
        }
        Route.Mixed(step = step, firstStep = firstStep)
    }

    private suspend fun FlowCollector<SwapExecutionProgress>.executeMixedSwap(
        payload: SwapPayload,
        route: Route.Mixed,
        visible: Flow<Boolean>,
    ) {
        val journal = executionJournalFactory.create(session.swapId, payload.metaAccountId, requireFinality = true).startingAt(route.firstStep)
        val prefix = payload.fee.onChainPrefix()
        swapService.swap(prefix, journal).collect { progress ->
            when (progress) {
                SwapProgress.Done -> finishPrefix(payload, route, visible)
                is SwapProgress.Failure -> {
                    progress.error.rethrowIfCancelled()
                    val id = SwapHistoryItemId(metaAccountId = payload.metaAccountId, swapId = session.swapId)
                    val credit = continuationInteractor.remainingCredit(id)
                    if (credit == null) {
                        emit(mapTransactionFailure(payload, progress))
                    } else {
                        emit(Remaining(id = id, credit = credit, reason = Remaining.Reason.REVIEW))
                    }
                }
                is SwapProgress.StepStarted, is SwapProgress.TransactionTracked -> emit(SwapExecutionProgress.Transaction(progress))
            }
        }
    }

    private suspend fun FlowCollector<SwapExecutionProgress>.finishPrefix(
        payload: SwapPayload,
        route: Route.Mixed,
        visible: Flow<Boolean>,
    ) {
        val id = SwapHistoryItemId(metaAccountId = payload.metaAccountId, swapId = session.swapId)
        val result = runCatchingCancellable {
            val scope = CoroutineScope(currentCoroutineContext()).childScope()
            try {
                val review = continuationInteractor.review(id, scope).getOrThrow()
                val expected = SwapSession.Start.Continue(firstStep = route.firstStep + payload.fee.segments.lastIndex, order = SwapSession.Order.New)
                check(review.session.start == expected)
                val deposit = review.payload
                check(deposit.fee.segments.size == 1)
                check(continuationInteractor.acceptsDeposit(payload, deposit))
                deposit
            } finally {
                scope.cancel()
            }
        }
        val deposit = result.getOrElse { error ->
            emitRemaining(id, error.remainingReason())
            return
        }
        val reviewed = deposit.reviewedSwapLimit() as SwapLimit.SpecifiedIn
        val floor = maxOf(reviewed.amountOutMin, payload.reviewedSwapLimit().amountOutMin)
        executeDeposit(deposit, route.step, visible, afterPrefix = true, limit = reviewed.copy(amountOutMin = floor))
    }

    private suspend fun FlowCollector<SwapExecutionProgress>.executeDeposit(
        payload: SwapPayload,
        step: SwapStepReference,
        visible: Flow<Boolean>,
        afterPrefix: Boolean,
        limit: SwapLimit = payload.reviewedSwapLimit(),
    ) = coroutineScope {
        val result = runCatchingCancellable {
            awaitDepositState(observe = { orderState(payload.metaAccountId) }) {
                submitDepositOrRecover(payload, step, limit)
            }
        }
        val order = result.getOrElse { error ->
            if (!afterPrefix) throw error

            val id = SwapHistoryItemId(metaAccountId = payload.metaAccountId, swapId = session.swapId)
            emitRemaining(id, error.remainingReason())
            return@coroutineScope
        }
        emitOrderProgress(payload.metaAccountId, order, visible, recovering = afterPrefix || session.start is SwapSession.Start.Continue)
    }

    private suspend fun FlowCollector<SwapExecutionProgress>.emitRemaining(id: SwapHistoryItemId, reason: Remaining.Reason) {
        val credit = continuationInteractor.remainingCredit(id)
        if (credit == null) {
            emit(SwapExecutionProgress.RestoreCheckpoint)
        } else {
            emit(Remaining(id = id, credit = credit, reason = reason))
        }
    }

    @Throws(IllegalStateException::class)
    private suspend fun FlowCollector<SwapExecutionProgress>.executeOnChainSwap(payload: SwapPayload) {
        val journal = executionJournalFactory.create(session.swapId, payload.metaAccountId)
        if (!swapService.isDeepSwapAllowed(payload.metaAccountId)) {
            check(payload.fee.segments.size == 1) { "A delayed signer cannot execute a multi-step route" }
            val submission = swapService.submitFirstSwapStep(payload.fee, journal).getOrThrow()
            showReceivedAsset(payload)
            emit(SwapResult.Submitted(submission))
            return
        }

        swapService.swap(payload.fee, journal).collect { progress ->
            val update = when (progress) {
                SwapProgress.Done -> {
                    showReceivedAsset(payload)
                    SwapResult.Completed
                }
                is SwapProgress.Failure -> mapTransactionFailure(payload, progress)
                is SwapProgress.StepStarted, is SwapProgress.TransactionTracked -> SwapExecutionProgress.Transaction(progress)
            }
            emit(update)
        }
    }

    private suspend fun mapTransactionFailure(payload: SwapPayload, failure: SwapProgress.Failure): SwapExecutionProgress {
        val error = failure.error
        error.rethrowIfCancelled()
        if (requiresTracking(payload)) return SwapExecutionProgress.Transaction(failure)

        val stage = when {
            error is CrossChainDeliveryFailedException -> FailureStage.DELIVERY_FAILED
            failure.transaction?.failedOnChain == true || error is DispatchError -> FailureStage.REJECTED
            failure.transaction != null -> FailureStage.UNKNOWN
            else -> error.failureStage()
        }
        return SwapResult.Failed(error = error, stage = stage)
    }

    private suspend fun showReceivedAsset(payload: SwapPayload) {
        runCatchingCancellable {
            val assetOut = payload.fee.segments.last().operation.assetOut
            showReceivedAssetUseCase.onOwnFundsReceivedByWallet(payload.metaAccountId, assetOut)
        }.onFailure { error ->
            Log.w("Swaps", "Failed to show the received asset", error)
        }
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
        recovering: Boolean = false,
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

    private fun Throwable.isDepositRestriction(): Boolean {
        return this is SwapRegionUnavailableException || this is WatchOnlySwapOrderException || this is DelayedSwapDepositException
    }

    private fun Throwable.failureStage(): FailureStage = when {
        this is SigningCancelledException || this is SwapOperationSubmissionException.SimulationFailed -> FailureStage.BEFORE_SUBMISSION
        isDepositRestriction() -> FailureStage.BEFORE_SUBMISSION
        this is DispatchError -> FailureStage.REJECTED
        else -> FailureStage.UNKNOWN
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

private sealed interface Route {

    data object OnChain : Route

    class Deposit(val step: SwapStepReference) : Route

    class Mixed(val step: SwapStepReference, val firstStep: Int) : Route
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

// Retain the original reserve for later fees when executing the first transaction.
private fun SwapFee.onChainPrefix(): SwapFee = SwapFee(
    segments = segments.dropLast(1),
    intermediateSegmentFeesInAssetIn = intermediateSegmentFeesInAssetIn,
    additionalMaxAmountDeduction = additionalMaxAmountDeduction,
    route = route.dropLast(1)
)

private fun SwapExecutionObserver.startingAt(firstStep: Int): SwapExecutionObserver {
    if (firstStep == 0) return this
    return object : SwapExecutionObserver {
        override suspend fun start(segmentIndex: Int, segment: SwapFee.SwapSegment, limit: SwapLimit): SwapExecutionObserver.Segment {
            return this@startingAt.start(firstStep + segmentIndex, segment, limit)
        }
    }
}
