package io.novafoundation.nova.feature_swap_impl.domain.interactor

import io.novafoundation.nova.common.base.errors.SigningCancelledException
import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFeeBase
import io.novafoundation.nova.feature_account_api.data.signer.SubmissionHierarchy
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.OnChainSwapEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionObserver
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_api.domain.model.SwapMaxAdditionalAmountDeduction
import io.novafoundation.nova.feature_swap_api.domain.model.SwapProgress
import io.novafoundation.nova.feature_swap_api.domain.model.SwapProgressStep
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.SwapSubmittedTransaction
import io.novafoundation.nova.feature_swap_api.domain.model.SwapSubmissionResult
import io.novafoundation.nova.feature_swap_api.domain.model.fee.SubmissionOnlyAtomicSwapOperationFee
import io.novafoundation.nova.feature_swap_api.domain.model.routeId
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapService
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.PathRoughFeeEstimation
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedEdge
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedPath
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapExecutionJournalFactory
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapPreparationInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepReference
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecutionTracker
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrderInteractor
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrderState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Result.FailureStage
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapSession
import io.novafoundation.nova.feature_swap_impl.domain.swap.reviewedSwapLimit
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.ShowReceivedAssetUseCase
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetWithAmount
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.thenThrowUnsafe
import io.novafoundation.nova.test_shared.whenever
import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import io.novafoundation.nova.runtime.repository.ChainStateRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions

@OptIn(ExperimentalCoroutinesApi::class)
class SwapExecutionInteractorTest {

    private val session = SwapSession(swapId = "swap", orderAttemptId = OrderAttemptId.fromString("attempt"))

    private val swapService = mock(SwapService::class.java)

    private val preparationInteractor = mock(SwapPreparationInteractor::class.java)

    private val executionJournalFactory = mock(SwapExecutionJournalFactory::class.java)

    private val orderInteractor = mock(ExternalSwapOrderInteractor::class.java)

    private val executionTracker = mock(ExternalSwapExecutionTracker::class.java)

    private val showReceivedAssetUseCase = mock(ShowReceivedAssetUseCase::class.java)

    private val executionObserver = mock(SwapExecutionObserver::class.java)

    private val interactor = SwapExecutionInteractor(
        session = session,
        swapService = swapService,
        preparationInteractor = preparationInteractor,
        executionJournalFactory = executionJournalFactory,
        orderInteractor = orderInteractor,
        executionTracker = executionTracker,
        chainStateRepository = mock(ChainStateRepository::class.java),
        showReceivedAssetUseCase = showReceivedAssetUseCase,
    )

    @Test
    fun `one transaction containing several route edges stays on confirm`() {
        val payload = payload(edges = 2, segments = 1)

        assertFalse(interactor.requiresTracking(payload))
        verifyNoInteractions(preparationInteractor, swapService, orderInteractor)
    }

    @Test
    fun `multiple executable steps require tracking`() {
        assertTrue(interactor.requiresTracking(payload(edges = 2, segments = 2)))
    }

    @Test
    fun `direct external exchange requires tracking`() {
        assertTrue(interactor.requiresTracking(payload(external = true)))
    }

    @Test
    fun `single immediate swap saves its exact confirmed terms before executing`() = runTest {
        val payload = payload()
        whenever(swapService.isDeepSwapAllowed(7)).thenReturn(true)
        whenever(executionJournalFactory.create("swap", 7)).thenReturn(executionObserver)
        whenever(swapService.swap(payload.fee, executionObserver)).thenReturn(flowOf(SwapProgress.Done))

        assertSame(SwapExecutionProgress.Result.Completed, interactor.executeSingleSwap(payload))

        val order = inOrder(preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
        order.verify(preparationInteractor).prepare("swap", 7, payload.swapQuote, payload.fee, payload.slippage)
        order.verify(executionJournalFactory).create("swap", 7)
        order.verify(swapService).swap(payload.fee, executionObserver)
        order.verify(showReceivedAssetUseCase).onOwnFundsReceivedByWallet(7, payload.swapQuote.assetOut.fullId)
        verify(swapService, never()).submitFirstSwapStep(any(), any())
        verifyNoInteractions(orderInteractor, executionTracker)
    }

    @Test
    fun `single delayed swap returns its original submission hierarchy`() = runTest {
        val payload = payload()
        val hierarchy = mock(SubmissionHierarchy::class.java)
        val submission = SwapSubmissionResult(submissionHierarchy = hierarchy)
        whenever(swapService.isDeepSwapAllowed(7)).thenReturn(false)
        whenever(executionJournalFactory.create("swap", 7)).thenReturn(executionObserver)
        whenever(swapService.submitFirstSwapStep(payload.fee, executionObserver)).thenReturn(Result.success(submission))

        val result = interactor.executeSingleSwap(payload) as SwapExecutionProgress.Result.Submitted

        assertSame(submission, result.result)
        assertSame(hierarchy, result.result.submissionHierarchy)
        verify(swapService, never()).swap(any(), any())
        verifyNoInteractions(orderInteractor, executionTracker)
    }

    @Test
    fun `preparation failure does not start signing or provider requests`() = runTest {
        val payload = payload()
        val error = IOException("History could not be saved")
        whenever(preparationInteractor.prepare("swap", 7, payload.swapQuote, payload.fee, payload.slippage)).thenThrowUnsafe(error)

        val result = interactor.executeSingleSwap(payload) as SwapExecutionProgress.Result.Failed

        assertSame(error, result.error)
        assertEquals(FailureStage.BEFORE_SUBMISSION, result.stage)
        verifyNoInteractions(executionJournalFactory, orderInteractor, executionTracker, showReceivedAssetUseCase)
        verify(swapService, never()).swap(any(), any())
        verify(swapService, never()).submitFirstSwapStep(any(), any())
    }

    @Test
    fun `cancelled preparation propagates cancellation before any execution`() = runTest {
        val payload = payload()
        val cancellation = CancellationException("Stopped")
        whenever(preparationInteractor.prepare("swap", 7, payload.swapQuote, payload.fee, payload.slippage))
            .thenThrowUnsafe(cancellation)

        val result = runCatching { interactor.executeSingleSwap(payload) }

        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(cancellation.message, result.exceptionOrNull()?.message)
        verifyNoInteractions(executionJournalFactory, orderInteractor, executionTracker, showReceivedAssetUseCase)
        verify(swapService, never()).swap(any(), any())
        verify(swapService, never()).submitFirstSwapStep(any(), any())
    }

    @Test
    fun `mixed route stays disabled before creating history or a provider order`() = runTest {
        val payload = payload(edges = 2, segments = 2, external = true)

        val result = interactor.startSwap(payload, visible = flowOf(true)).toList().single() as SwapExecutionProgress.Result.Failed

        assertTrue(result.error is IllegalArgumentException)
        assertEquals(FailureStage.UNKNOWN, result.stage)
        verifyNoInteractions(preparationInteractor, executionJournalFactory, swapService, orderInteractor, executionTracker, showReceivedAssetUseCase)
    }

    @Test
    fun `external execution is cold and reserves the reviewed deposit only when collected`() = runTest {
        val payload = payload(external = true)
        val limit = payload.reviewedSwapLimit()
        whenever(submitDeposit(payload)).thenReturn(ExternalSwapOrderState.Created)

        val progress = interactor.startSwap(payload, visible = flowOf(true))

        verifyNoInteractions(preparationInteractor, orderInteractor, executionTracker)
        assertEquals(listOf(SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION), progress.toList())
        val order = inOrder(preparationInteractor, orderInteractor)
        order.verify(preparationInteractor).prepare("swap", 7, payload.swapQuote, payload.fee, payload.slippage)
        order.verify(orderInteractor).submitDeposit(
            metaAccountId = 7,
            step = SwapStepReference(swapId = "swap", stepId = "0"),
            attemptId = OrderAttemptId.fromString("attempt"),
            quote = payload.swapQuote,
            reviewedLimit = limit,
            fee = payload.fee.initialSubmissionFee,
        )
        verifyNoInteractions(executionTracker, swapService, executionJournalFactory)
    }

    @Test
    fun `signed external submission starts visible tracking only after deposit submission returns`() = runTest {
        val payload = payload(external = true)
        val limit = payload.reviewedSwapLimit()
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("attempt"))
        val execution = mock(ExternalSwapExecution::class.java)
        whenever(submitDeposit(payload)).thenReturn(ExternalSwapOrderState.DepositSubmissionUnknown)
        whenever(executionTracker.observeVisible(key)).thenReturn(flowOf(execution))

        val result = interactor.startSwap(payload, visible = flowOf(true)).toList().single() as SwapExecutionProgress.Order

        assertSame(execution, result.execution)
        val order = inOrder(orderInteractor, executionTracker)
        order.verify(orderInteractor).submitDeposit(
            metaAccountId = 7,
            step = SwapStepReference(swapId = "swap", stepId = "0"),
            attemptId = OrderAttemptId.fromString("attempt"),
            quote = payload.swapQuote,
            reviewedLimit = limit,
            fee = payload.fee.initialSubmissionFee,
        )
        order.verify(executionTracker).observeVisible(key)
    }

    @Test
    fun `background external screen does not register provider visibility`() = runTest {
        val payload = payload(external = true)
        whenever(submitDeposit(payload)).thenReturn(ExternalSwapOrderState.DepositSubmitted)

        assertTrue(interactor.startSwap(payload, visible = flowOf(false)).toList().isEmpty())

        verifyNoInteractions(executionTracker)
    }

    @Test
    fun `resuming tracking never repeats history preparation or deposit submission`() = runTest {
        val payload = payload(external = true)
        val limit = payload.reviewedSwapLimit()
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("attempt"))
        val execution = mock(ExternalSwapExecution::class.java)
        val visible = MutableStateFlow(true)
        whenever(submitDeposit(payload)).thenReturn(ExternalSwapOrderState.DepositSubmitted)
        whenever(executionTracker.observeVisible(key)).thenReturn(flowOf(execution))
        val collection = launch { interactor.startSwap(payload, visible).toList() }
        runCurrent()
        visible.value = false
        runCurrent()
        visible.value = true
        runCurrent()

        verify(preparationInteractor).prepare("swap", 7, payload.swapQuote, payload.fee, payload.slippage)
        verify(orderInteractor).submitDeposit(
            metaAccountId = 7,
            step = SwapStepReference(swapId = "swap", stepId = "0"),
            attemptId = key.attemptId,
            quote = payload.swapQuote,
            reviewedLimit = limit,
            fee = payload.fee.initialSubmissionFee,
        )
        verify(executionTracker, times(2)).observeVisible(key)
        collection.cancelAndJoin()
    }

    @Test
    fun `external submission error after a saved hash continues tracking the same order`() = runTest {
        val payload = payload(external = true)
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("attempt"))
        val execution = mock(ExternalSwapExecution::class.java)
        whenever(submitDeposit(payload)).thenThrowUnsafe(IOException("Node response lost"))
        whenever(orderInteractor.observeState(7, key.attemptId)).thenReturn(flowOf(ExternalSwapOrderState.DepositSubmissionUnknown))
        whenever(executionTracker.observeVisible(key)).thenReturn(flowOf(execution))

        val result = interactor.startSwap(payload, visible = flowOf(true)).toList().single() as SwapExecutionProgress.Order

        assertSame(execution, result.execution)
        verify(executionTracker).observeVisible(key)
    }

    @Test
    fun `lost provider creation response remains pending without starting a tracker`() = runTest {
        val payload = payload(external = true)
        whenever(submitDeposit(payload)).thenThrowUnsafe(IOException("Provider response lost"))
        whenever(orderInteractor.observeState(7, session.orderAttemptId)).thenReturn(flowOf(ExternalSwapOrderState.CreationPending))

        assertEquals(
            listOf(SwapExecutionProgress.Deposit.CREATION_PENDING),
            interactor.startSwap(payload, visible = flowOf(true)).toList()
        )

        verifyNoInteractions(executionTracker)
    }

    @Test
    fun `cancelled provider request propagates cancellation without a recovery request`() = runTest {
        val payload = payload(external = true)
        val cancellation = CancellationException("Stopped")
        whenever(submitDeposit(payload)).thenThrowUnsafe(cancellation)

        assertSame(cancellation, runCatching { interactor.startSwap(payload, visible = flowOf(true)).toList() }.exceptionOrNull())

        verify(orderInteractor, never()).observeState(7, session.orderAttemptId)
        verifyNoInteractions(executionTracker)
    }

    @Test
    fun `cancelled external signing keeps the same order identity for explicit confirmation`() = runTest {
        val payload = payload(external = true)
        val limit = payload.reviewedSwapLimit()
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("attempt"))
        val execution = mock(ExternalSwapExecution::class.java)
        whenever(submitDeposit(payload)).thenThrowUnsafe(SigningCancelledException()).thenReturn(ExternalSwapOrderState.DepositSubmitted)
        whenever(orderInteractor.observeState(7, key.attemptId)).thenReturn(flowOf(ExternalSwapOrderState.Created))
        whenever(executionTracker.observeVisible(key)).thenReturn(flowOf(execution))

        assertEquals(
            listOf(SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION),
            interactor.startSwap(payload, visible = flowOf(true)).toList()
        )
        verifyNoInteractions(executionTracker)
        val result = interactor.startSwap(payload, visible = flowOf(true)).toList().single() as SwapExecutionProgress.Order

        assertSame(execution, result.execution)
        verify(orderInteractor, times(2)).submitDeposit(
            metaAccountId = 7,
            step = SwapStepReference(swapId = "swap", stepId = "0"),
            attemptId = key.attemptId,
            quote = payload.swapQuote,
            reviewedLimit = limit,
            fee = payload.fee.initialSubmissionFee,
        )
    }

    @Test
    fun `recovery observes a signed order without preparing or submitting again`() = runTest {
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("attempt"))
        val execution = mock(ExternalSwapExecution::class.java)
        whenever(orderInteractor.observeState(7, key.attemptId)).thenReturn(flowOf(ExternalSwapOrderState.DepositSubmissionUnknown))
        whenever(executionTracker.observeVisible(key)).thenReturn(flowOf(execution))

        val result = interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList().single() as SwapExecutionProgress.Order

        assertSame(execution, result.execution)
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
        verify(orderInteractor).observeState(7, key.attemptId)
        verifyNoMoreInteractions(orderInteractor)
    }

    @Test
    fun `recovery during signing waits for the owner without requesting another signature`() = runTest {
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = session.orderAttemptId)
        val execution = mock(ExternalSwapExecution::class.java)
        whenever(orderInteractor.observeState(7, key.attemptId)).thenReturn(
            flowOf(ExternalSwapOrderState.DepositSigning, ExternalSwapOrderState.DepositSubmitted)
        )
        whenever(executionTracker.observeVisible(key)).thenReturn(flowOf(execution))

        val progress = interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList()

        assertSame(SwapExecutionProgress.Deposit.SIGNING, progress.first())
        assertSame(execution, (progress.last() as SwapExecutionProgress.Order).execution)
        verify(orderInteractor, times(2)).observeState(7, key.attemptId)
        verifyNoMoreInteractions(orderInteractor)
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory)
    }

    @Test
    fun `recovery of an unpaid order requires explicit confirmation`() = runTest {
        whenever(orderInteractor.observeState(7, session.orderAttemptId)).thenReturn(flowOf(ExternalSwapOrderState.Created))

        assertEquals(
            listOf(SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION),
            interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList()
        )

        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, executionTracker, showReceivedAssetUseCase)
    }

    @Test
    fun `recovery without a provider order leaves on-chain checkpoint restoration to the caller`() = runTest {
        whenever(orderInteractor.observeState(7, session.orderAttemptId)).thenReturn(flowOf(ExternalSwapOrderState.NotStarted))

        assertEquals(
            listOf(SwapExecutionProgress.RestoreCheckpoint),
            interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList()
        )

        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, executionTracker, showReceivedAssetUseCase)
    }

    @Test
    fun `overlapping starts cannot create a second execution`() = runTest {
        val payload = payload(edges = 2, segments = 2)
        val step = mock(SwapProgressStep::class.java)
        whenever(swapService.isDeepSwapAllowed(7)).thenReturn(true)
        whenever(executionJournalFactory.create("swap", 7)).thenReturn(executionObserver)
        whenever(swapService.swap(payload.fee, executionObserver)).thenReturn(
            flow {
                emit(SwapProgress.StepStarted(step))
                awaitCancellation()
            }
        )
        val first = launch { interactor.startSwap(payload, visible = flowOf(true)).toList() }
        runCurrent()

        val result = interactor.startSwap(payload, visible = flowOf(true)).toList().single() as SwapExecutionProgress.Result.Failed

        assertTrue(result.error is IllegalStateException)
        assertEquals(FailureStage.UNKNOWN, result.stage)
        verify(preparationInteractor).prepare("swap", 7, payload.swapQuote, payload.fee, payload.slippage)
        verify(swapService).swap(payload.fee, executionObserver)
        first.cancelAndJoin()
    }

    @Test
    fun `signed single-step transport failure keeps its outcome unknown`() = runTest {
        val payload = payload()
        val step = mock(SwapProgressStep::class.java)
        val error = IOException("Receipt unavailable")
        val transaction = SwapSubmittedTransaction(chainId = "chain", hash = "signed-hash", failedOnChain = false)
        whenever(swapService.isDeepSwapAllowed(7)).thenReturn(true)
        whenever(executionJournalFactory.create("swap", 7)).thenReturn(executionObserver)
        whenever(swapService.swap(payload.fee, executionObserver)).thenReturn(
            flowOf(SwapProgress.Failure(error = error, attemptedStep = step, transaction = transaction))
        )

        val result = interactor.executeSingleSwap(payload) as SwapExecutionProgress.Result.Failed

        assertSame(error, result.error)
        assertEquals(FailureStage.UNKNOWN, result.stage)
        verifyNoInteractions(showReceivedAssetUseCase)
    }

    @Test
    fun `a rejected receipt is not an unknown transaction or a retry before signing`() = runTest {
        val payload = payload()
        val step = mock(SwapProgressStep::class.java)
        val transaction = SwapSubmittedTransaction(chainId = "chain", hash = "signed-hash", failedOnChain = true)
        whenever(swapService.isDeepSwapAllowed(7)).thenReturn(true)
        whenever(executionJournalFactory.create("swap", 7)).thenReturn(executionObserver)
        whenever(swapService.swap(payload.fee, executionObserver)).thenReturn(
            flowOf(SwapProgress.Failure(error = IllegalStateException(), attemptedStep = step, transaction = transaction))
        )

        val result = interactor.executeSingleSwap(payload) as SwapExecutionProgress.Result.Failed

        assertEquals(FailureStage.REJECTED, result.stage)
        verifyNoInteractions(showReceivedAssetUseCase)
    }

    private suspend fun submitDeposit(payload: SwapPayload): ExternalSwapOrderState = orderInteractor.submitDeposit(
        metaAccountId = 7,
        step = SwapStepReference(swapId = "swap", stepId = "0"),
        attemptId = OrderAttemptId.fromString("attempt"),
        quote = payload.swapQuote,
        reviewedLimit = payload.reviewedSwapLimit(),
        fee = payload.fee.initialSubmissionFee,
    )

    private fun payload(edges: Int = 1, segments: Int = 1, external: Boolean = false): SwapPayload {
        val assets = (0..edges).map(::asset)
        val route = (0 until edges).map { index ->
            val edge = if (external && index == edges - 1) {
                mock(SwapGraphEdge::class.java)
            } else {
                mock(OnChainSwapEdge::class.java)
            }
            whenever(edge.from).thenReturn(assets[index].fullId)
            whenever(edge.to).thenReturn(assets[index + 1].fullId)
            whenever(edge.exchangeType).thenReturn(if (external && index == edges - 1) SwapExchangeType.EXCHANGER_A else SwapExchangeType.HYDRATION)
            edge
        }
        val origin = SubmissionOrigin.singleOrigin(byteArrayOf(7))
        val submissionFee = SubstrateFee(amount = BigInteger.ONE, submissionOrigin = origin, asset = assets.first())
        val segmentFee = SubmissionOnlyAtomicSwapOperationFee(submissionFee)
        val operations = (0 until segments).map { index ->
            val operation = mock(AtomicSwapOperation::class.java)
            val from = if (segments == 1) assets.first() else assets[index]
            val to = if (segments == 1) assets.last() else assets[index + 1]
            whenever(operation.assetIn).thenReturn(from.fullId)
            whenever(operation.assetOut).thenReturn(to.fullId)
            whenever(operation.estimatedSwapLimit).thenReturn(
                SwapLimit.SpecifiedIn(amountIn = BigInteger.TEN, amountOutQuote = BigInteger.valueOf(20), amountOutMin = BigInteger.valueOf(18))
            )
            operation
        }
        val fee = SwapFee(
            segments = operations.map { operation ->
                SwapFee.SwapSegment(
                    fee = segmentFee,
                    operation = operation,
                    netFlow = SwapFee.SwapSegment.SegmentNetFlow(
                        amountIn = BigInteger.TEN,
                        amountOut = BigInteger.valueOf(20),
                        amountOutMin = BigInteger.valueOf(18),
                    )
                )
            },
            intermediateSegmentFeesInAssetIn = SubstrateFeeBase(amount = BigInteger.ZERO, asset = assets.first()),
            additionalMaxAmountDeduction = SwapMaxAdditionalAmountDeduction(fromCountedTowardsEd = BigInteger.ZERO),
            route = route.map { it.routeId() },
        )
        val quote = SwapQuote(
            amountIn = ChainAssetWithAmount(chainAsset = assets.first(), amount = BigInteger.TEN),
            amountOut = ChainAssetWithAmount(chainAsset = assets.last(), amount = BigInteger.valueOf(20)),
            requestedAmount = BigInteger.TEN,
            priceImpact = Fraction.ZERO,
            quotedPath = QuotedPath(
                direction = SwapDirection.SPECIFIED_IN,
                path = route.map { edge -> QuotedEdge(quotedAmount = BigInteger.TEN, quote = BigInteger.valueOf(20), edge = edge) },
                roughFeeEstimation = PathRoughFeeEstimation.zero(),
                netAmountOut = BigInteger.valueOf(20),
            ),
            executionEstimate = null,
            direction = SwapDirection.SPECIFIED_IN,
        )
        return SwapPayload(fee = fee, swapQuote = quote, slippage = Fraction.ZERO, metaAccountId = 7)
    }

    private fun asset(id: Int): Chain.Asset = Chain.Asset(
        icon = null,
        id = id,
        priceId = null,
        chainId = "chain",
        symbol = TokenSymbol("T$id"),
        precision = 2.asPrecision(),
        buyProviders = emptyMap(),
        sellProviders = emptyMap(),
        staking = emptyList(),
        type = Chain.Asset.Type.Native,
        source = Chain.Asset.Source.DEFAULT,
        name = "T$id",
    )
}
