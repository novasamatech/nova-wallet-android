package io.novafoundation.nova.feature_swap_impl.domain.history

import java.io.IOException
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.common.utils.Fraction.Companion.fractions
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.common.utils.isPositive
import io.novasama.substrate_sdk_android.hash.isPositive
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.PathRoughFeeEstimation
import io.novafoundation.nova.feature_swap_impl.domain.swap.calculatePriceImpact
import io.novafoundation.nova.common.validation.ValidationStatus
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationFailure
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentCurrency.Asset.Companion.toFeePaymentCurrency
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuoteArgs
import io.novafoundation.nova.feature_swap_api.domain.model.amountOutMin
import io.novafoundation.nova.feature_swap_api.domain.model.toExecuteArgs
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedEdge
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedPath
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderRepository
import io.novafoundation.nova.feature_swap_impl.data.repository.SwapHistoryRepository
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAAmountConstraints
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapContinuation.Funding
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapContinuation.Order
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapInteractor
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrder
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapSession
import io.novafoundation.nova.feature_swap_impl.domain.swap.reviewedSwapLimit
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.usesEvmTransfers
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TokenRepository
import io.novafoundation.nova.feature_wallet_api.domain.model.planksFromAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.asset
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.math.BigDecimal
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private const val REVIEW_TIMEOUT_MILLIS = 30_000L
private const val MAX_FEE_ESTIMATES = 3

/** Prepares only the untouched suffix. Reading history never creates an order or starts a signature. */
class SwapContinuationInteractor @Inject constructor(
    private val historyRepository: SwapHistoryRepository,
    private val orderRepository: ExchangerAOrderRepository,
    private val tokenRepository: TokenRepository,
    private val chainRegistry: ChainRegistry,
    private val swapInteractor: SwapInteractor,
    private val amountConstraints: ExchangerAAmountConstraints,
) {

    suspend fun review(id: SwapHistoryItemId, scope: CoroutineScope): Result<SwapContinuationReview> = runCatchingCancellable {
        checkNotNull(
            withTimeoutOrNull(REVIEW_TIMEOUT_MILLIS) {
                val record = record(id)
                val continuation = record.requireContinuation()
                val payload = quoteRemaining(record, continuation, scope)
                SwapContinuationReview(payload = payload, session = continuation.session(id))
            }
        ) { "The remaining route is unavailable" }
    }

    @Throws(IllegalStateException::class)
    private suspend fun record(id: SwapHistoryItemId): SwapHistoryRecord {
        return checkNotNull(historyRepository.observeDetails(id.metaAccountId, id.swapId).first())
    }

    suspend fun remainingRoute(id: SwapHistoryItemId): SwapRemainingRoute {
        val record = historyRepository.observeDetails(id.metaAccountId, id.swapId).first() ?: return SwapRemainingRoute.Unavailable
        return remainingRoute(record)
    }

    internal fun remainingRoute(record: SwapHistoryRecord): SwapRemainingRoute {
        val continuation = record.continuation as? SwapContinuation.Available ?: return SwapRemainingRoute.Unavailable
        return when (val funding = continuation.funding) {
            Funding.Direct -> SwapRemainingRoute.Unavailable
            is Funding.Received -> SwapRemainingRoute.Available(record = record, credit = funding.credit)
        }
    }

    // Re-read after Review. A new order, a hash or a changed segment must invalidate stale confirmations.
    @Throws(IllegalStateException::class)
    suspend fun checkReview(session: SwapSession, payload: SwapPayload): SwapStepReference {
        val id = SwapHistoryItemId(metaAccountId = payload.metaAccountId, swapId = session.swapId)
        val record = record(id)
        val continuation = record.requireContinuation()
        val current = continuation.session(id, session.orderAttemptId)
        check(payload.swapQuote.simulation == record.simulation)
        check(payload.slippage.inFraction == record.slippage)
        check(current.start == session.start && current.orderAttemptId == session.orderAttemptId)
        val remaining = record.steps.drop(continuation.firstStep)
        check(payload.swapQuote.direction == SwapDirection.SPECIFIED_IN)
        check(payload.swapQuote.assetIn.fullId == remaining.first().assetIn.id && payload.swapQuote.assetOut.fullId == record.assetOut)
        check(payload.fee.route == remaining.route())
        check(payload.fee.segments.size == remaining.size)
        remaining.zip(payload.fee.segments).forEach { (step, segment) ->
            check(step.assetIn.id == segment.operation.assetIn && step.assetOut.id == segment.operation.assetOut)
        }
        val order = when (val order = continuation.order) {
            is Order.Unpaid -> {
                check(payload.swapQuote.planksIn == payload.swapQuote.assetIn.exactPlanks(order.execution.payAmount))
                SwapStepReference.Order.Existing(order.execution.orderId)
            }
            is Order.CreationInterrupted -> SwapStepReference.Order.RetryCreation(order.key.attemptId.value)
            Order.New -> SwapStepReference.Order.Create
        }
        checkBudget(continuation.funding, payload)
        checkFee(payload)
        val stepId = record.steps.dropLast(1).sumOf { it.route.size }.toString()
        return SwapStepReference(swapId = session.swapId, stepId = stepId, order = order)
    }

    /** Automatic progression is restricted to the reviewed price floor, fee and signer. */
    suspend fun acceptsDeposit(original: SwapPayload, deposit: SwapPayload): Boolean {
        if (original.metaAccountId != deposit.metaAccountId) return false
        if (original.swapQuote.simulation != deposit.swapQuote.simulation) return false
        val expected = original.fee.segments.last()
        val fee = deposit.fee.initialSubmissionFee.fee
        val reviewed = expected.fee.submissionFee.fee
        // Automatic progression must not replace the reviewed gas limit or pricing, even if the total reserve is unchanged.
        if ((fee is EvmFee || reviewed is EvmFee) && fee != reviewed) return false
        if (fee.asset.fullId != reviewed.asset.fullId || fee.amount > reviewed.amount || fee.submissionOrigin != reviewed.submissionOrigin) return false
        if (deposit.swapQuote.assetIn.fullId != expected.operation.assetIn || deposit.swapQuote.assetOut.fullId != expected.operation.assetOut) return false
        if (deposit.swapQuote.planksOut < original.reviewedSwapLimit().amountOutMin) return false

        return passesReviewedValidation(deposit)
    }

    /** Validation returns only its most serious failure, so an accepted one is set aside until nothing else is hidden behind it. */
    private suspend fun passesReviewedValidation(deposit: SwapPayload): Boolean {
        val accepted = mutableSetOf<SwapValidationFailure>()
        while (true) {
            val validationSystem = swapInteractor.validationSystem(deposit.metaAccountId, accepted.toSet())
            val status = validationSystem.validate(deposit).getOrThrow()
            if (status !is ValidationStatus.NotValid) return true

            val reason = status.reason
            // The user has already reviewed this price floor, and rounding the deposit can leave dust on its own.
            val reviewed = reason is SwapValidationFailure.HighPriceImpact || reason is SwapValidationFailure.TooSmallRemainingBalance
            if (!reviewed || !accepted.add(reason)) return false
        }
    }

    @Throws(IOException::class, IllegalStateException::class, SwapRegionUnavailableException::class)
    private suspend fun quoteRemaining(
        record: SwapHistoryRecord,
        continuation: SwapContinuation.Available,
        scope: CoroutineScope,
    ): SwapPayload {
        val steps = record.steps.drop(continuation.firstStep)
        val pay = chainRegistry.asset(steps.first().assetIn.id)
        val receive = chainRegistry.asset(record.assetOut)
        val fee = checkNotNull(record.submissionFees[continuation.firstStep])
        val feeAsset = chainRegistry.asset(fee.chainAssetId)
        val order = continuation.order
        val available = when (val funding = continuation.funding) {
            Funding.Direct -> pay.exactPlanks(record.amountIn)
            is Funding.Received -> funding.credit.amount
        }
        val reserved = if (feeAsset.fullId == pay.fullId && continuation.funding is Funding.Received) fee.amount else Balance.ZERO
        val fixedPay = order is Order.Unpaid || continuation.funding == Funding.Direct
        var amount = if (order is Order.Unpaid) pay.exactPlanks(order.execution.payAmount) else available - reserved
        val slippage = record.slippage.fractions
        val route = steps.route()

        // Changing the transfer amount can change its SCALE length and therefore its fee.
        repeat(MAX_FEE_ESTIMATES) {
            check(amount.isPositive())
            if (steps.size == 1 && !fixedPay) amount = amountConstraints.roundDepositDown(pay, amount)
            check(amount.isPositive())
            val args = SwapQuoteArgs(
                tokenIn = tokenRepository.getToken(pay),
                tokenOut = tokenRepository.getToken(receive),
                amount = amount,
                swapDirection = SwapDirection.SPECIFIED_IN,
                metaAccountId = record.id.metaAccountId,
                route = route
            )
            val quote = when (order) {
                is Order.Unpaid -> existingOrderQuote(args, order, scope)
                Order.New, is Order.CreationInterrupted -> swapInteractor.quote(args, scope).getOrThrow()
            }
            check(quote.simulation == record.simulation) { "Restore the original ChangeNOW simulation setting before continuing" }
            check(quote.planksIn == amount && quote.assetIn.fullId == pay.fullId && quote.assetOut.fullId == receive.fullId)
            val feeArgs = quote.toExecuteArgs(
                slippage = slippage,
                firstSegmentFees = feeAsset.toFeePaymentCurrency(),
                metaAccountId = record.id.metaAccountId,
                depositAddress = (order as? Order.Unpaid)?.execution?.depositAddress,
            )
            val swapFee = swapInteractor.estimateFee(feeArgs)
            check(swapFee.route == route)
            val payload = SwapPayload(fee = swapFee, swapQuote = quote, slippage = slippage, metaAccountId = record.id.metaAccountId)
            val spendable = available - swapFee.totalFeeAmount(pay)
            if (fixedPay || amount <= spendable) {
                checkBudget(continuation.funding, payload)
                return payload
            }
            amount = spendable
        }
        error("The fee did not stabilize")
    }

    @Throws(IOException::class, IllegalStateException::class, SwapRegionUnavailableException::class)
    private suspend fun existingOrderQuote(args: SwapQuoteArgs, order: Order.Unpaid, scope: CoroutineScope): SwapQuote {
        val pay = args.tokenIn.configuration
        val receive = args.tokenOut.configuration
        val status = orderRepository.orderStatus(order.key, pay)
        check(status is ExternalSwapOrder.AwaitingDeposit && status.orderId == order.execution.orderId)
        check(status.depositAddress == order.execution.depositAddress)
        check(pay.exactPlanks(status.payAmount) == args.amount)
        val amountOut = receive.exactPlanks(status.receiveAmount)
        val edge = swapInteractor.resolveRoute(checkNotNull(args.route), scope).single()
        val reviewed = QuotedEdge(quotedAmount = args.amount, quote = amountOut, edge = edge)
        return SwapQuote(
            amountIn = pay.withAmount(args.amount),
            amountOut = receive.withAmount(amountOut),
            priceImpact = args.calculatePriceImpact(args.amount, amountOut),
            quotedPath = QuotedPath(
                direction = args.swapDirection,
                path = listOf(reviewed),
                roughFeeEstimation = PathRoughFeeEstimation.zero(),
                netAmountOut = amountOut,
                requestedAmount = args.amount,
            ),
            executionEstimate = null,
            direction = args.swapDirection,
            requestedAmount = args.amount
        )
    }

    private suspend fun checkFee(payload: SwapPayload) {
        if (payload.fee.segments.size == 1 && payload.swapQuote.assetIn.usesEvmTransfers()) {
            // The sender checks the reviewed gas terms against the actual recipient before signing.
            // Repricing a placeholder here would reject valid confirmations on every base-fee change.
            check(payload.fee.initialSubmissionFee.fee is EvmFee)
            return
        }

        val payment = payload.fee.initialSubmissionFee.asset.toFeePaymentCurrency()
        val fresh = swapInteractor.estimateFee(payload.swapQuote.toExecuteArgs(payload.slippage, payment, payload.metaAccountId))
        check(fresh.route == payload.fee.route && fresh.segments.size == payload.fee.segments.size)
        fresh.segments.zip(payload.fee.segments).forEachIndexed { index, (actual, reviewed) ->
            check(actual.fee.historyFees(index) == reviewed.fee.historyFees(index)) { "The fee or signing account changed" }
        }
    }
}

internal fun SwapHistoryRecord.requireContinuation(): SwapContinuation.Available {
    val current = continuation
    check(current is SwapContinuation.Available) { "No unsent step is available for review" }
    return current
}

private fun SwapContinuation.Available.session(id: SwapHistoryItemId, newAttempt: OrderAttemptId = OrderAttemptId.create()): SwapSession {
    val attemptId = when (order) {
        Order.New, is Order.CreationInterrupted -> newAttempt
        is Order.Unpaid -> order.key.attemptId
    }
    val mode = when (order) {
        Order.New -> SwapSession.Order.New
        is Order.CreationInterrupted -> SwapSession.Order.Interrupted(order.key.attemptId)
        is Order.Unpaid -> SwapSession.Order.Unpaid
    }
    return SwapSession(
        swapId = id.swapId,
        orderAttemptId = attemptId,
        start = SwapSession.Start.Continue(firstStep = firstStep, order = mode)
    )
}

private fun Chain.Asset.exactPlanks(amount: BigDecimal): Balance {
    check(amount.isPositive && amount.stripTrailingZeros().scale() <= precision.value)
    return planksFromAmount(amount)
}

@Throws(IllegalStateException::class)
internal fun checkBudget(funding: Funding, payload: SwapPayload) {
    if (funding is Funding.Received) {
        val quote = payload.swapQuote
        check(quote.direction == SwapDirection.SPECIFIED_IN && funding.credit.chainAssetId == quote.assetIn.fullId)
        check(quote.planksIn + payload.fee.totalFeeAmount(quote.assetIn) <= funding.credit.amount) { "Deposit exceeds the confirmed receipt" }
    }
}
