package io.novafoundation.nova.feature_swap_impl.domain.interactor

import io.novafoundation.nova.feature_swap_impl.domain.history.SwapRemainingRoute
import io.novafoundation.nova.common.data.storage.DebugSettings
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.requireCurrentMode
import android.util.Log
import io.novafoundation.nova.common.di.scope.ScreenScope
import io.novafoundation.nova.common.utils.inBackground
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.requireAddressIn
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionObserver
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_api.domain.model.amountOutMin
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapContinuationInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Remaining
import io.novafoundation.nova.feature_swap_impl.domain.swap.endsWithSingleExternalExchange
import io.novafoundation.nova.common.utils.childScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import io.novafoundation.nova.feature_swap_api.domain.model.SwapProgress
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapService
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationFailure
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationSystem
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapExecutionJournalFactory
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapPreparationInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepReference
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Transaction
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Result as SwapResult
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Result.FailureStage
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapSession
import io.novafoundation.nova.feature_swap_impl.domain.swap.reviewedSwapLimit
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.ShowReceivedAssetUseCase
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import javax.inject.Inject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.sync.Mutex

@ScreenScope
class SwapExecutionInteractor @Inject internal constructor(
    private val session: SwapSession,
    private val debugSettings: DebugSettings,
    private val swapService: SwapService,
    private val swapInteractor: SwapInteractor,
    private val preparationInteractor: SwapPreparationInteractor,
    private val continuationInteractor: SwapContinuationInteractor,
    private val executionJournalFactory: SwapExecutionJournalFactory,
    private val externalExecutionInteractor: ExternalSwapExecutionInteractor,
    private val showReceivedAssetUseCase: ShowReceivedAssetUseCase,
    private val accountRepository: AccountRepository,
    private val chainRegistry: ChainRegistry,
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
                is Route.Deposit -> emitAll(externalExecutionInteractor.executeDeposit(payload, route.step, visible, afterPrefix = false))
                is Route.WithTransactions -> executeTransactions(payload, route, visible)
            }
        }
    }.catch { error ->
        emit(error.toSwapFailure())
    }

    fun restoreProgress(metaAccountId: Long, visible: Flow<Boolean>): Flow<SwapExecutionProgress> {
        return externalExecutionInteractor.restoreProgress(metaAccountId, visible)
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
        if (payload.swapQuote.hasExternalStep) {
            debugSettings.requireCurrentMode(payload.swapQuote)
            requireExternalWallet(payload)
        }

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

    @Throws(IllegalStateException::class, NoSuchElementException::class)
    private suspend fun requireExternalWallet(payload: SwapPayload) {
        val wallet = accountRepository.getSelectedMetaAccount()
        check(wallet.id == payload.metaAccountId) { "The selected wallet has changed. Review the swap again." }
        val receiveChain = chainRegistry.getChain(payload.swapQuote.assetOut.chainId)
        wallet.requireAddressIn(receiveChain)
    }

    @Throws(IllegalStateException::class)
    private suspend fun FlowCollector<SwapExecutionProgress>.executeTransactions(
        payload: SwapPayload,
        route: Route.WithTransactions,
        visible: Flow<Boolean>,
    ) {
        val journal = executionJournalFactory.create(session.swapId, payload.metaAccountId, requireFinality = route is Route.Mixed)
        if (route is Route.OnChain && !swapService.isDeepSwapAllowed(payload.metaAccountId)) {
            check(payload.fee.segments.size == 1) { "A delayed signer cannot execute a multi-step route" }
            val submission = swapService.submitFirstSwapStep(payload.fee, journal).getOrThrow()
            showReceivedAsset(payload)
            emit(SwapResult.Submitted(submission))
            return
        }

        val transactions = when (route) {
            Route.OnChain -> swapService.swap(payload.fee, journal)
            is Route.Mixed -> swapService.swap(payload.fee.onChainPrefix(), journal.startingAt(route.firstStep))
        }
        transactions.collect { progress ->
            when (progress) {
                is SwapProgress.StepStarted -> emit(Transaction.Started(progress.step))
                is SwapProgress.TransactionTracked -> emit(Transaction.Tracked(step = progress.step, transaction = progress.transaction))
                is SwapProgress.Failure -> emit(transactionFailure(payload, route, progress))
                SwapProgress.Done -> when (route) {
                    Route.OnChain -> {
                        showReceivedAsset(payload)
                        emit(SwapResult.Completed)
                    }
                    is Route.Mixed -> finishPrefix(payload, route, visible)
                }
            }
        }
    }

    private suspend fun transactionFailure(
        payload: SwapPayload,
        route: Route.WithTransactions,
        progress: SwapProgress.Failure,
    ): SwapExecutionProgress {
        val failure = progress.error.toSwapFailure(progress.transaction)
        if (!requiresTracking(payload)) return failure

        val transactionFailure = SwapExecutionProgress.TransactionFailed(
            step = progress.attemptedStep,
            transaction = progress.transaction,
            failure = failure
        )
        if (route !is Route.Mixed) return transactionFailure

        val id = SwapHistoryItemId(metaAccountId = payload.metaAccountId, swapId = session.swapId)
        return when (val remaining = continuationInteractor.remainingRoute(id)) {
            is SwapRemainingRoute.Available -> Remaining(route = remaining, reason = Remaining.Reason.REVIEW)
            SwapRemainingRoute.Unavailable -> transactionFailure
        }
    }

    private suspend fun FlowCollector<SwapExecutionProgress>.finishPrefix(
        payload: SwapPayload,
        route: Route.Mixed,
        visible: Flow<Boolean>,
    ) {
        emit(SwapExecutionProgress.Deposit.PREPARING)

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
            emit(externalExecutionInteractor.remainingProgress(id, error))
            return
        }
        val reviewed = deposit.reviewedSwapLimit() as SwapLimit.SpecifiedIn
        val floor = maxOf(reviewed.amountOutMin, payload.reviewedSwapLimit().amountOutMin)
        emitAll(
            externalExecutionInteractor.executeDeposit(
                payload = deposit,
                step = route.step,
                visible = visible,
                afterPrefix = true,
                limit = reviewed.copy(amountOutMin = floor)
            )
        )
    }

    private suspend fun showReceivedAsset(payload: SwapPayload) {
        runCatchingCancellable {
            val assetOut = payload.fee.segments.last().operation.assetOut
            showReceivedAssetUseCase.onOwnFundsReceivedByWallet(payload.metaAccountId, assetOut)
        }.onFailure { error ->
            Log.w("Swaps", "Failed to show the received asset", error)
        }
    }
}

private sealed interface Route {

    sealed interface WithTransactions : Route

    data object OnChain : WithTransactions

    class Deposit(val step: SwapStepReference) : Route

    class Mixed(val step: SwapStepReference, val firstStep: Int) : WithTransactions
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
