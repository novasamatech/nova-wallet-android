package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.common.utils.Fraction.Companion.percents
import io.novafoundation.nova.common.validation.CompositeValidation
import io.novafoundation.nova.common.validation.ValidationStatus
import io.novafoundation.nova.common.validation.ValidationSystem
import io.novafoundation.nova.common.validation.valid
import io.novafoundation.nova.common.validation.validationError
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidation
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationFailure
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.common.utils.Fraction.Companion.fractions
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFeeBase
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFeeArgs
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_api.domain.model.SwapMaxAdditionalAmountDeduction
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.fee.SubmissionOnlyAtomicSwapOperationFee
import io.novafoundation.nova.feature_swap_api.domain.model.routeId
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.PathRoughFeeEstimation
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedEdge
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedPath
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderRepository
import io.novafoundation.nova.feature_swap_impl.data.repository.SwapHistoryRepository
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAAmountConstraints
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapInteractor
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrder
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapSession
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TokenRepository
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.Token
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.test_shared.whenever
import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions

@OptIn(ExperimentalCoroutinesApi::class)
class SwapContinuationInteractorTest {

    private val historyRepository = mock(SwapHistoryRepository::class.java)

    private val orderRepository = mock(ExchangerAOrderRepository::class.java)

    private val tokenRepository = mock(TokenRepository::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val swapInteractor = mock(SwapInteractor::class.java)

    private val amountConstraints = ExchangerAAmountConstraints()

    private val interactor = SwapContinuationInteractor(
        historyRepository = historyRepository,
        orderRepository = orderRepository,
        tokenRepository = tokenRepository,
        chainRegistry = chainRegistry,
        swapInteractor = swapInteractor,
        amountConstraints = amountConstraints,
    )

    private val origin = createHistoryAsset(id = FullChainAssetId(chainId = "hydration", assetId = 0), symbol = "HDX", precision = 2)

    private val pay = createHistoryAsset(id = FullChainAssetId(chainId = "polkadot", assetId = 0), symbol = "DOT", precision = 2)

    private val receive = createHistoryAsset(id = FullChainAssetId(chainId = "bittensor", assetId = 0), symbol = "TAO", precision = 2)

    private val payAsset = requireNotNull(pay.chainAsset)

    private val receiveAsset = requireNotNull(receive.chainAsset)

    private val id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap")

    private val attemptId = OrderAttemptId.fromString("attempt")

    private val edge = mock(SwapGraphEdge::class.java).also { edge ->
        whenever(edge.from).thenReturn(pay.id)
        whenever(edge.to).thenReturn(receive.id)
        whenever(edge.exchangeType).thenReturn(SwapExchangeType.EXCHANGER_A)
    }

    @Test
    fun `the receipt budget includes the deposit fee and permits the exact boundary`() {
        val payload = payload(amount = 90, feeAmount = 10)
        checkBudget(SwapContinuation.Funding.Received(pay.id.withAmount(BigInteger.valueOf(100))), payload)

        assertTrue(
            runCatching {
                checkBudget(SwapContinuation.Funding.Received(pay.id.withAmount(BigInteger.valueOf(99))), payload)
            }.exceptionOrNull() is IllegalStateException
        )
    }

    @Test
    fun `a fee paid in another currency does not consume the receipt asset`() {
        val payload = payload(amount = 100, feeAmount = 50, feeAsset = receiveAsset)

        checkBudget(SwapContinuation.Funding.Received(pay.id.withAmount(BigInteger.valueOf(100))), payload)
    }

    @Test
    fun `a different receipt asset or specified out direction cannot fund continuation`() {
        val payload = payload()
        val funding = SwapContinuation.Funding.Received(pay.id.withAmount(BigInteger.valueOf(100)))

        assertTrue(runCatching { checkBudget(SwapContinuation.Funding.Received(origin.id.withAmount(BigInteger.valueOf(100))), payload) }.isFailure)
        assertTrue(runCatching { checkBudget(funding, payload.copy(swapQuote = payload.swapQuote.copy(direction = SwapDirection.SPECIFIED_OUT))) }.isFailure)
    }

    @Test
    fun `remaining credit comes from the saved receipt without querying balances or creating orders`() = runTest {
        val original = record()
        whenever(historyRepository.observeDetails(7, "swap")).thenReturn(flowOf(original))

        val remaining = interactor.remainingRoute(id) as SwapRemainingRoute.Available
        assertEquals(original, remaining.record)
        assertEquals(pay.id.withAmount(BigInteger.valueOf(100)), remaining.credit)
        verifyNoInteractions(orderRepository, tokenRepository, chainRegistry, swapInteractor)
    }

    @Test
    fun `missing history or unconfirmed prefix has no spendable receipt`() = runTest {
        val saved = record()
        val prefix = saved.steps.first() as SwapHistoryStep.OnChain
        val unknown = prefix.copy(execution = prefix.execution?.copy(state = SwapStepExecution.State.SubmissionUnknown))
        whenever(historyRepository.observeDetails(7, "swap")).thenReturn(flowOf(null), flowOf(saved.copy(steps = listOf(unknown, saved.steps.last()))))

        assertEquals(SwapRemainingRoute.Unavailable, interactor.remainingRoute(id))
        assertEquals(SwapRemainingRoute.Unavailable, interactor.remainingRoute(id))
        verifyNoInteractions(orderRepository, tokenRepository, chainRegistry, swapInteractor)
    }

    @Test
    fun `review reports missing history without quoting or reserving an order`() = runTest {
        whenever(historyRepository.observeDetails(7, "swap")).thenReturn(flowOf(null))

        assertTrue(interactor.review(id, backgroundScope).isFailure)
        verifyNoInteractions(orderRepository, tokenRepository, chainRegistry, swapInteractor)
    }

    @Test
    fun `review preserves caller cancellation`() = runTest {
        val cancellation = CancellationException("screen closed")
        whenever(historyRepository.observeDetails(7, "swap")).thenReturn(flow { throw cancellation })

        val failure = runCatching { interactor.review(id, backgroundScope) }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(cancellation.message, failure?.message)
        verifyNoInteractions(orderRepository, tokenRepository, chainRegistry, swapInteractor)
    }

    @Test
    fun `a real requote cannot continue the simulated step after a confirmed transfer`() = runTest {
        val saved = record()
        val external = saved.steps.last() as SwapHistoryStep.ExchangerA
        val simulated = saved.copy(steps = saved.steps.dropLast(1) + external.copy(simulation = ChangeNowSimulation.COMPLETED))
        val live = payload()
        prepareQuoteReview(simulated, live)

        assertTrue(interactor.review(id, backgroundScope).isFailure)
        assertTrue(runCatching { interactor.checkReview(session(), live) }.isFailure)
        verifyNoInteractions(orderRepository)
        verify(swapInteractor, never()).estimateFee(any())
    }

    @Test
    fun `review quotes the mixed suffix from the receipt after its fee and keeps the original destination`() = runTest {
        val reviewed = payload()
        prepareQuoteReview(record(), reviewed)
        whenever(swapInteractor.quote(any(), any())).thenAnswer { invocation ->
            val args = invocation.getArgument<io.novafoundation.nova.feature_swap_api.domain.model.SwapQuoteArgs>(0)
            assertEquals(BigInteger.valueOf(90), args.amount)
            assertEquals(7L, args.metaAccountId)
            assertEquals(listOf(edge.routeId()), args.route)
            assertEquals(SwapDirection.SPECIFIED_IN, args.swapDirection)
            reviewed.swapQuote
        }

        val result = interactor.review(id, backgroundScope).getOrThrow()

        assertEquals(pay.id, result.payload.swapQuote.amountIn.chainAsset.let { FullChainAssetId(chainId = it.chainId, assetId = it.id) })
        assertEquals(receive.id, result.payload.swapQuote.amountOut.chainAsset.let { FullChainAssetId(chainId = it.chainId, assetId = it.id) })
        assertEquals("swap", result.session.swapId)
        assertEquals(SwapSession.Start.Continue(firstStep = 1, order = SwapSession.Order.New), result.session.start)
        verifyNoInteractions(orderRepository)
    }

    @Test
    fun `review reuses the saved unpaid order amount and refreshes its provider receive quote`() = runTest {
        val reviewed = payload()
        prepareQuoteReview(record(order = unpaidOrder()), reviewed)
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = attemptId)
        whenever(orderRepository.orderStatus(key, payAsset)).thenReturn(
            ExternalSwapOrder.AwaitingDeposit(
                orderId = "provider-order",
                depositAddress = "deposit",
                payAmount = BigDecimal("0.90"),
                receiveAmount = BigDecimal("2.50"),
                pollAfterSeconds = 10,
            )
        )

        val result = interactor.review(id, backgroundScope).getOrThrow()

        assertEquals(attemptId, result.session.orderAttemptId)
        assertEquals(SwapSession.Start.Continue(firstStep = 1, order = SwapSession.Order.Unpaid), result.session.start)
        assertEquals(BigInteger.valueOf(90), result.payload.swapQuote.planksIn)
        assertEquals(BigInteger.valueOf(250), result.payload.swapQuote.planksOut)
        verify(swapInteractor, never()).quote(any(), any())
        verify(orderRepository).orderStatus(key, payAsset)
        verifyNoMoreInteractions(orderRepository)
    }

    @Test
    fun `unpaid EVM review estimates the saved deposit address and retains those gas terms until the sender checks them`() = runTest {
        val recipient = "0x" + "ab".repeat(20)
        whenever(payAsset.type).thenReturn(Chain.Asset.Type.EvmNative)
        val fee = EvmFee(
            gasLimit = 2.toBigInteger(),
            gasPricing = GasPricing.Eip1559(maxPriorityFeePerGas = BigInteger.ONE, maxFeePerGas = 5.toBigInteger(), expectedFeePerGas = 3.toBigInteger()),
            submissionOrigin = SubmissionOrigin.singleOrigin(ByteArray(20) { 7 }),
            asset = payAsset,
        )
        val reviewed = payload(submission = fee)
        prepareQuoteReview(record(order = unpaidOrder().copy(depositAddress = recipient)), reviewed)
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = attemptId)
        whenever(orderRepository.orderStatus(key, payAsset)).thenReturn(
            ExternalSwapOrder.AwaitingDeposit(
                orderId = "provider-order",
                depositAddress = recipient,
                payAmount = BigDecimal("0.90"),
                receiveAmount = BigDecimal("2.50"),
                pollAfterSeconds = 10,
            )
        )
        whenever(swapInteractor.estimateFee(any())).thenAnswer {
            val args = it.getArgument<SwapFeeArgs>(0)
            assertEquals(recipient, args.depositAddress)
            assertEquals(7L, args.metaAccountId)
            reviewed.fee
        }

        val result = interactor.review(id, backgroundScope).getOrThrow()
        val step = interactor.checkReview(result.session, result.payload)

        assertEquals(SwapStepReference.Order.Existing("provider-order"), step.order)
        assertEquals(fee, result.payload.fee.initialSubmissionFee.fee)
        verify(swapInteractor).estimateFee(any())
        verify(swapInteractor, never()).quote(any(), any())
    }

    @Test
    fun `automatic deposit cannot change the reviewed gas terms within the same total reserve`() = runTest {
        val fee = EvmFee(
            gasLimit = 2.toBigInteger(),
            gasPricing = GasPricing.Legacy(gasPrice = 5.toBigInteger()),
            submissionOrigin = SubmissionOrigin.singleOrigin(ByteArray(20) { 7 }),
            asset = payAsset,
        )
        val repriced = fee.copy(gasLimit = 5.toBigInteger(), gasPricing = GasPricing.Legacy(gasPrice = 2.toBigInteger()))
        assertFalse(interactor.acceptsDeposit(payload(submission = fee), payload(submission = repriced)))
        verifyNoInteractions(swapInteractor)
    }

    @Test
    fun `automatic deposit ignores warnings already covered by the reviewed price floor but not errors`() = runTest {
        val dust = SwapValidationFailure.TooSmallRemainingBalance(
            assetIn = payAsset,
            remainingBalance = BigInteger.ONE,
            assetInExistentialDeposit = BigInteger.TEN,
        )
        val priceImpact = SwapValidationFailure.HighPriceImpact(25.percents)
        val blocking = SwapValidationFailure.NonPositiveAmount

        for (covered in listOf(emptyList(), listOf(dust), listOf(priceImpact), listOf(dust, priceImpact))) {
            stubValidationFailures(covered)
            assertTrue(interactor.acceptsDeposit(payload(), payload()))
            stubValidationFailures(covered + blocking)
            assertFalse(interactor.acceptsDeposit(payload(), payload()))
        }
    }

    @Test
    fun `automatic deposit stops when a failed check was hidden by an accepted warning`() = runTest {
        val priceImpact = SwapValidationFailure.HighPriceImpact(25.percents)
        stubValidationFailures(listOf(priceImpact), checkFailure = IOException("balance unavailable"))

        val failure = runCatching { interactor.acceptsDeposit(payload(), payload()) }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals("balance unavailable", failure?.message)
    }

    // Mirrors the production system, where every failure is an error and only the first one is returned.
    private fun stubValidationFailures(failures: List<SwapValidationFailure>, checkFailure: IOException? = null) {
        whenever(swapInteractor.validationSystem(eq(7L), any())).thenAnswer { call ->
            val acknowledged = call.getArgument<Set<SwapValidationFailure>>(1)
            val checks = failures.filterNot { it in acknowledged }.map { reason -> validation { validationError(reason) } }
            ValidationSystem(CompositeValidation(checks + validation { checkFailure?.let { throw it } ?: valid() }))
        }
    }

    private fun validation(check: () -> ValidationStatus<SwapValidationFailure>) = object : SwapValidation {
        override suspend fun validate(value: SwapPayload): ValidationStatus<SwapValidationFailure> = check()
    }

    @Test
    fun `a provider order which no longer accepts payment cannot be confirmed`() = runTest {
        prepareQuoteReview(record(order = unpaidOrder()), payload())
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = attemptId)
        whenever(orderRepository.orderStatus(key, payAsset)).thenReturn(
            ExternalSwapOrder.Blocked(orderId = "provider-order", reason = ExternalSwapOrder.BlockReason.NOT_AWAITING_DEPOSIT)
        )

        assertTrue(interactor.review(id, backgroundScope).isFailure)
        verify(orderRepository).orderStatus(key, payAsset)
        verifyNoMoreInteractions(orderRepository)
    }

    @Test
    fun `explicit retry after losing POST reserves a new attempt under the same step`() = runTest {
        val saved = record(order = unpaidOrder())
        val external = saved.steps.last() as SwapHistoryStep.ExchangerA
        val interrupted = external.attempts.single().copy(state = ExternalSwapHistoryState.CreationPending)
        val withLostResponse = saved.copy(steps = listOf(saved.steps.first(), external.copy(attempts = listOf(interrupted))))
        prepareQuoteReview(withLostResponse, payload())

        val review = interactor.review(id, backgroundScope).getOrThrow()
        assertTrue(review.session.orderAttemptId != attemptId)
        val step = interactor.checkReview(review.session, review.payload)
        assertEquals(SwapStepReference.Order.RetryCreation(attemptId.value), step.order)
        assertEquals("swap", step.swapId)
        assertEquals("1", step.stepId)
        verifyNoInteractions(orderRepository)
    }

    @Test
    fun `a fresh confirmation keeps the swap and suffix identity`() = runTest {
        val payload = payload()
        whenever(historyRepository.observeDetails(7, "swap")).thenReturn(flowOf(record()))
        whenever(swapInteractor.estimateFee(any())).thenReturn(payload.fee)

        assertEquals(
            SwapStepReference(swapId = "swap", stepId = "1", order = SwapStepReference.Order.Create),
            interactor.checkReview(session(), payload)
        )
        verifyNoInteractions(orderRepository, tokenRepository, chainRegistry)
    }

    @Test
    fun `a continuation after a batch points to the final edge without multiplying executions`() = runTest {
        val saved = record()
        val prefix = saved.steps.first() as SwapHistoryStep.OnChain
        val intermediate = createHistoryAsset(id = FullChainAssetId(chainId = "hydration", assetId = 1), symbol = "X", precision = 2)
        val batch = prefix.copy(
            route = listOf(
                prefix.route.single().copy(assetOut = intermediate),
                prefix.route.single().copy(assetIn = intermediate),
            )
        )
        val payload = payload()
        whenever(historyRepository.observeDetails(7, "swap")).thenReturn(flowOf(saved.copy(steps = listOf(batch, saved.steps.last()))))
        whenever(swapInteractor.estimateFee(any())).thenReturn(payload.fee)

        assertEquals("2", interactor.checkReview(session(), payload).stepId)
    }

    @Test
    fun `a saved unpaid order is reused after confirmation without reserving another attempt`() = runTest {
        val payload = payload()
        whenever(historyRepository.observeDetails(7, "swap")).thenReturn(flowOf(record(order = unpaidOrder())))
        whenever(swapInteractor.estimateFee(any())).thenReturn(payload.fee)

        val step = interactor.checkReview(session(order = SwapSession.Order.Unpaid), payload)

        assertEquals(SwapStepReference.Order.Existing("provider-order"), step.order)
        verifyNoInteractions(orderRepository, tokenRepository, chainRegistry)
    }

    @Test
    fun `changed continuation offset or order mode invalidates an old confirmation`() = runTest {
        whenever(historyRepository.observeDetails(7, "swap")).thenReturn(flowOf(record()))

        assertTrue(runCatching { interactor.checkReview(session(firstStep = 0), payload()) }.isFailure)
        assertTrue(runCatching { interactor.checkReview(session(order = SwapSession.Order.Unpaid), payload()) }.isFailure)
        verifyNoInteractions(swapInteractor, orderRepository)
    }

    @Test
    fun `a hash recorded after review prevents a second signature`() = runTest {
        val signed = unpaidOrder().copy(signedHash = "signed", depositState = ExternalSwapExecution.DepositState.SubmissionUnknown)
        whenever(historyRepository.observeDetails(7, "swap")).thenReturn(flowOf(record(order = signed)))

        assertTrue(runCatching { interactor.checkReview(session(order = SwapSession.Order.Unpaid), payload()) }.isFailure)
        verifyNoInteractions(swapInteractor, orderRepository)
    }

    @Test
    fun `changed slippage and amount above the proven receipt are rejected before fee estimation`() = runTest {
        whenever(historyRepository.observeDetails(7, "swap")).thenReturn(flowOf(record()))

        assertTrue(runCatching { interactor.checkReview(session(), payload().copy(slippage = 0.01.fractions)) }.isFailure)
        assertTrue(runCatching { interactor.checkReview(session(), payload(amount = 100, feeAmount = 1)) }.isFailure)
        verifyNoInteractions(swapInteractor, orderRepository)
    }

    @Test
    fun `increased fee and changed signing account require another confirmation`() = runTest {
        val reviewed = payload()
        whenever(historyRepository.observeDetails(7, "swap")).thenReturn(flowOf(record()))
        val higherFee = payload(feeAmount = 11).fee
        val otherSigner = payload(signer = byteArrayOf(9)).fee
        whenever(swapInteractor.estimateFee(any())).thenReturn(higherFee, otherSigner)

        assertTrue(runCatching { interactor.checkReview(session(), reviewed) }.isFailure)
        assertTrue(runCatching { interactor.checkReview(session(), reviewed) }.isFailure)
        verifyNoInteractions(orderRepository)
    }

    @Test
    fun `an unpaid order cannot silently change its fixed deposit amount`() = runTest {
        whenever(historyRepository.observeDetails(7, "swap")).thenReturn(flowOf(record(order = unpaidOrder())))

        assertTrue(runCatching { interactor.checkReview(session(order = SwapSession.Order.Unpaid), payload(amount = 89)) }.isFailure)
        verifyNoInteractions(swapInteractor, orderRepository)
    }

    @Test
    fun `fee estimation receives the explicit operation wallet and reviewed slippage`() = runTest {
        val reviewed = payload()
        whenever(historyRepository.observeDetails(7, "swap")).thenReturn(flowOf(record()))
        whenever(swapInteractor.estimateFee(any())).thenAnswer { invocation ->
            val args = invocation.getArgument<SwapFeeArgs>(0)
            assertEquals(7L, args.metaAccountId)
            assertEquals(Fraction.ZERO, args.slippage)
            assertEquals(listOf(edge), args.executionPath.map { it.quotedSwapEdge.edge })
            reviewed.fee
        }

        interactor.checkReview(session(), reviewed)

        verify(historyRepository).observeDetails(7, "swap")
    }

    private fun session(firstStep: Int = 1, order: SwapSession.Order = SwapSession.Order.New) = SwapSession(
        swapId = "swap",
        orderAttemptId = attemptId,
        start = SwapSession.Start.Continue(firstStep = firstStep, order = order),
    )

    private suspend fun prepareQuoteReview(saved: SwapHistoryRecord, reviewed: SwapPayload) {
        whenever(historyRepository.observeDetails(7, "swap")).thenReturn(flowOf(saved))
        val payChain = mock(Chain::class.java)
        val receiveChain = mock(Chain::class.java)
        whenever(payChain.assetsById).thenReturn(mapOf(pay.id.assetId to payAsset))
        whenever(receiveChain.assetsById).thenReturn(mapOf(receive.id.assetId to receiveAsset))
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(mapOf(pay.id.chainId to payChain, receive.id.chainId to receiveChain)))
        val tokenIn = mock(Token::class.java)
        val tokenOut = mock(Token::class.java)
        whenever(tokenIn.configuration).thenReturn(payAsset)
        whenever(tokenOut.configuration).thenReturn(receiveAsset)
        whenever(tokenIn.planksToFiat(any())).thenReturn(BigDecimal.ZERO)
        whenever(tokenOut.planksToFiat(any())).thenReturn(BigDecimal.ZERO)
        whenever(tokenRepository.getToken(payAsset)).thenReturn(tokenIn)
        whenever(tokenRepository.getToken(receiveAsset)).thenReturn(tokenOut)
        whenever(swapInteractor.resolveRoute(any(), any())).thenReturn(listOf(edge))
        whenever(swapInteractor.quote(any(), any())).thenReturn(Result.success(reviewed.swapQuote))
        whenever(swapInteractor.estimateFee(any())).thenReturn(reviewed.fee)
    }

    private fun record(order: ExternalSwapExecution? = null): SwapHistoryRecord {
        val prefix = SwapHistoryStep.OnChain(
            route = listOf(SwapHistoryStep.RouteEdge(exchangeType = SwapExchangeType.CROSS_CHAIN, assetIn = origin, assetOut = pay, poolId = null)),
            execution = SwapStepExecution(
                chainId = origin.id.chainId,
                createdAt = 1,
                signedHash = "prefix-hash",
                blockHash = "prefix-block",
                state = SwapStepExecution.State.Completed(BigInteger.valueOf(100)),
            ),
        )
        val external = SwapHistoryStep.ExchangerA(
            route = listOf(SwapHistoryStep.RouteEdge(exchangeType = SwapExchangeType.EXCHANGER_A, assetIn = pay, assetOut = receive, poolId = null)),
            attempts = order?.let {
                listOf(
                    SwapHistoryStep.ExchangerA.OrderAttempt(
                        attemptIndex = 0,
                        key = OrderAttemptKey(metaAccountId = 7, attemptId = attemptId),
                        state = ExternalSwapHistoryState.Created(it),
                    )
                )
            }.orEmpty(),
        )
        return SwapHistoryRecord(
            id = id,
            amountIn = BigDecimal("10000"),
            estimatedAmountOut = BigDecimal.TEN,
            createdAt = 1,
            steps = listOf(prefix, external),
            slippage = 0.0,
            submissionFees = mapOf(1 to pay.id.withAmount(BigInteger.TEN)),
        )
    }

    private fun payload(
        amount: Long = 90,
        feeAmount: Long = 10,
        feeAsset: Chain.Asset = payAsset,
        signer: ByteArray = byteArrayOf(7),
        submission: SubmissionFee = SubstrateFee(
            amount = BigInteger.valueOf(feeAmount),
            submissionOrigin = SubmissionOrigin.singleOrigin(signer),
            asset = feeAsset,
        ),
    ): SwapPayload {
        val amountIn = BigInteger.valueOf(amount)
        val amountOut = BigInteger.valueOf(200)
        val operation = mock(AtomicSwapOperation::class.java)
        whenever(operation.assetIn).thenReturn(pay.id)
        whenever(operation.assetOut).thenReturn(receive.id)
        whenever(operation.estimatedSwapLimit).thenReturn(SwapLimit.SpecifiedIn(amountIn = amountIn, amountOutQuote = amountOut, amountOutMin = amountOut))
        val fee = SwapFee(
            segments = listOf(
                SwapFee.SwapSegment(
                    fee = SubmissionOnlyAtomicSwapOperationFee(submission),
                    operation = operation,
                    netFlow = SwapFee.SwapSegment.SegmentNetFlow(amountIn = amountIn, amountOut = amountOut, amountOutMin = amountOut),
                )
            ),
            intermediateSegmentFeesInAssetIn = SubstrateFeeBase(amount = BigInteger.ZERO, asset = payAsset),
            additionalMaxAmountDeduction = SwapMaxAdditionalAmountDeduction(fromCountedTowardsEd = BigInteger.ZERO),
            route = listOf(edge.routeId()),
        )
        val quote = SwapQuote(
            amountIn = payAsset.withAmount(amountIn),
            amountOut = receiveAsset.withAmount(amountOut),
            priceImpact = Fraction.ZERO,
            quotedPath = QuotedPath(
                direction = SwapDirection.SPECIFIED_IN,
                path = listOf(QuotedEdge(quotedAmount = amountIn, quote = amountOut, edge = edge)),
                roughFeeEstimation = PathRoughFeeEstimation.zero(),
                netAmountOut = amountOut,
                requestedAmount = amountIn,
            ),
            executionEstimate = null,
            direction = SwapDirection.SPECIFIED_IN,
            requestedAmount = amountIn,
        )
        return SwapPayload(fee = fee, swapQuote = quote, slippage = Fraction.ZERO, metaAccountId = 7)
    }

    private fun unpaidOrder() = ExternalSwapExecution(
        orderId = "provider-order",
        payAsset = pay.id,
        receiveAsset = receive.id,
        payAmount = BigDecimal("0.90"),
        expectedReceiveAmount = BigDecimal("2"),
        actualPayAmount = null,
        actualReceiveAmount = null,
        refundAmount = null,
        depositAddress = "deposit",
        payoutAddress = "payout",
        refundAddress = "refund",
        signedHash = null,
        depositTxHash = null,
        payoutTxHash = null,
        refundTxHash = null,
        status = ExternalSwapExecution.Status.AWAITING_DEPOSIT,
        pollAfterSeconds = null,
        updatedAt = null,
        depositState = ExternalSwapExecution.DepositState.ReadyToSubmit,
    )
}
