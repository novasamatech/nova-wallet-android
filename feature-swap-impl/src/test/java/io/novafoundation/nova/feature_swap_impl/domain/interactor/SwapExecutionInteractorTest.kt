package io.novafoundation.nova.feature_swap_impl.domain.interactor

import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.common.data.storage.DebugSettings
import io.novafoundation.nova.common.base.errors.SigningCancelledException
import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFeeBase
import io.novafoundation.nova.feature_account_api.data.signer.SubmissionHierarchy
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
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
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapContinuationInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapContinuationReview
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepReference
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrderInteractor
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrderState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapRemainingRoute
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Result.FailureStage
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapSession
import io.novafoundation.nova.feature_swap_impl.domain.swap.reviewedSwapLimit
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.ShowReceivedAssetUseCase
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetWithAmount
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.thenThrowUnsafe
import io.novafoundation.nova.test_shared.whenever
import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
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
import org.junit.Before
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

    private val continuationInteractor = mock(SwapContinuationInteractor::class.java)

    private val executionJournalFactory = mock(SwapExecutionJournalFactory::class.java)

    private val orderInteractor = mock(ExternalSwapOrderInteractor::class.java)

    private val historyInteractor = mock(SwapHistoryInteractor::class.java)

    private val showReceivedAssetUseCase = mock(ShowReceivedAssetUseCase::class.java)

    private val executionObserver: SwapExecutionObserver = mock(SwapExecutionObserver::class.java)

    private val swapInteractor = mock(SwapInteractor::class.java)

    private val chainStateRepository = mock(ChainStateRepository::class.java)

    private val accountRepository = mock(AccountRepository::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val wallet = mock(MetaAccount::class.java)

    private val receiveChain = mock(Chain::class.java)

    private val debugSettings = mock(DebugSettings::class.java).also {
        whenever(it.changeNowSimulation()).thenReturn(ChangeNowSimulation.DISABLED)
    }

    private val externalExecutionInteractor = ExternalSwapExecutionInteractor(
        session = session,
        orderInteractor = orderInteractor,
        historyInteractor = historyInteractor,
        continuationInteractor = continuationInteractor,
        chainStateRepository = chainStateRepository,
    )

    private val interactor = SwapExecutionInteractor(
        debugSettings = debugSettings,
        session = session,
        swapService = swapService,
        swapInteractor = swapInteractor,
        preparationInteractor = preparationInteractor,
        continuationInteractor = continuationInteractor,
        executionJournalFactory = executionJournalFactory,
        externalExecutionInteractor = externalExecutionInteractor,
        showReceivedAssetUseCase = showReceivedAssetUseCase,
        accountRepository = accountRepository,
        chainRegistry = chainRegistry,
    )

    @Before
    fun setupExternalWallet() = runTest {
        whenever(continuationInteractor.remainingRoute(any<SwapHistoryRecord>())).thenCallRealMethod()
        whenever(accountRepository.getSelectedMetaAccount()).thenReturn(wallet)
        whenever(wallet.id).thenReturn(7)
        whenever(chainRegistry.getChain("chain")).thenReturn(receiveChain)
        whenever(receiveChain.addressPrefix).thenReturn(42)
        whenever(wallet.accountIdIn(receiveChain)).thenReturn(ByteArray(32) { 7 })
    }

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
    fun `a changed wallet blocks direct and mixed external routes before saving or signing`() = runTest {
        whenever(wallet.id).thenReturn(8)

        listOf(payload(external = true), payload(edges = 2, segments = 2, external = true)).forEach { payload ->
            val result = interactor.startSwap(payload, visible = flowOf(true)).toList().single() as SwapExecutionProgress.Result.Failed

            assertTrue(result.error is IllegalStateException)
            assertEquals(FailureStage.BEFORE_SUBMISSION, result.stage)
        }

        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, orderInteractor, historyInteractor, showReceivedAssetUseCase)
    }

    @Test
    fun `a missing destination account blocks direct and mixed routes before their first real step`() = runTest {
        whenever(wallet.accountIdIn(receiveChain)).thenReturn(null)
        whenever(chainRegistry.getChain("receive")).thenReturn(receiveChain)

        val direct = payload(external = true, receiveChainId = "receive")
        val mixed = payload(edges = 2, segments = 2, external = true, receiveChainId = "receive")
        listOf(direct, mixed).forEach { payload ->
            val result = interactor.startSwap(payload, visible = flowOf(true)).toList().single() as SwapExecutionProgress.Result.Failed

            assertTrue(result.error is NoSuchElementException)
            assertEquals(FailureStage.BEFORE_SUBMISSION, result.stage)
        }

        verify(chainRegistry, times(2)).getChain("receive")
        verify(chainRegistry, never()).getChain("chain")
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, orderInteractor, historyInteractor, showReceivedAssetUseCase)
    }

    @Test
    fun `the wallet check runs on collection of a new external start`() = runTest {
        val progress = interactor.startSwap(payload(edges = 2, segments = 2, external = true), visible = flowOf(true))
        verifyNoInteractions(accountRepository, chainRegistry)
        whenever(wallet.id).thenReturn(8)

        val result = progress.toList().single() as SwapExecutionProgress.Result.Failed

        assertEquals(FailureStage.BEFORE_SUBMISSION, result.stage)
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, orderInteractor)
    }

    @Test
    fun `wallet lookup cancellation never prepares or starts an external route`() = runTest {
        val cancellation = CancellationException("Wallet lookup cancelled")
        whenever(accountRepository.getSelectedMetaAccount()).thenThrowUnsafe(cancellation)

        val result = runCatching { interactor.startSwap(payload(external = true), visible = flowOf(true)).toList() }

        assertSame(cancellation, result.exceptionOrNull())
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, orderInteractor)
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
        verifyNoInteractions(orderInteractor, historyInteractor)
        verifyNoInteractions(accountRepository, chainRegistry)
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
        verifyNoInteractions(orderInteractor, historyInteractor)
    }

    @Test
    fun `preparation failure does not start signing or provider requests`() = runTest {
        val payload = payload()
        val error = IOException("History could not be saved")
        whenever(preparationInteractor.prepare("swap", 7, payload.swapQuote, payload.fee, payload.slippage)).thenThrowUnsafe(error)

        val result = interactor.executeSingleSwap(payload) as SwapExecutionProgress.Result.Failed

        assertSame(error, result.error)
        assertEquals(FailureStage.BEFORE_SUBMISSION, result.stage)
        verifyNoInteractions(executionJournalFactory, orderInteractor, historyInteractor, showReceivedAssetUseCase)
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
        verifyNoInteractions(executionJournalFactory, orderInteractor, historyInteractor, showReceivedAssetUseCase)
        verify(swapService, never()).swap(any(), any())
        verify(swapService, never()).submitFirstSwapStep(any(), any())
    }

    @Test
    fun `an external step cannot be batched into the on-chain segment`() = runTest {
        val payload = payload(edges = 2, segments = 1, external = true)

        val result = interactor.startSwap(payload, visible = flowOf(true)).toList().single() as SwapExecutionProgress.Result.Failed

        assertTrue(result.error is IllegalArgumentException)
        assertEquals(FailureStage.UNKNOWN, result.stage)
        verifyNoInteractions(preparationInteractor, executionJournalFactory, swapService, orderInteractor, historyInteractor, showReceivedAssetUseCase)
    }

    @Test
    fun `external execution is cold and passes the reviewed EVM fee to the deposit without its display label`() = runTest {
        val fee = evmDepositFee()
        val payload = payload(external = true, evmFee = fee)
        val limit = payload.reviewedSwapLimit()
        whenever(submitDeposit(payload)).thenReturn(ExternalSwapOrderState.Created)

        val progress = interactor.startSwap(payload, visible = flowOf(true))

        verifyNoInteractions(preparationInteractor, orderInteractor, historyInteractor)
        assertEquals(listOf(SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION), progress.toList())
        val order = inOrder(preparationInteractor, orderInteractor)
        order.verify(preparationInteractor).prepare("swap", 7, payload.swapQuote, payload.fee, payload.slippage)
        order.verify(orderInteractor).submitDeposit(
            metaAccountId = 7,
            step = SwapStepReference(swapId = "swap", stepId = "0"),
            attemptId = OrderAttemptId.fromString("attempt"),
            quote = payload.swapQuote,
            reviewedLimit = limit,
            fee = fee,
        )
        verifyNoInteractions(historyInteractor, swapService, executionJournalFactory)
    }

    @Test
    fun `gas recheck failure after order creation offers review of the same unpaid order`() = runTest {
        val payload = payload(external = true, evmFee = evmDepositFee())
        val attempt = OrderAttemptId.fromString("attempt")
        whenever(submitDeposit(payload)).thenThrow(IllegalStateException("Gas limit changed"))
        whenever(orderInteractor.observeState(7, attempt)).thenReturn(flowOf(ExternalSwapOrderState.Created))

        val result = interactor.startSwap(payload, visible = flowOf(true)).toList().single() as SwapExecutionProgress.ReviewOrder

        assertEquals(SwapExecutionProgress.ReviewOrder.Reason.UNPAID, result.reason)
        assertEquals(SwapHistoryItemId(metaAccountId = 7, swapId = session.swapId), result.id)
        verifyNoInteractions(historyInteractor, swapService, executionJournalFactory)
    }

    @Test
    fun `a signed deposit starts visible tracking even when submission returns immediately`() = runTest {
        val payload = payload(external = true)
        val limit = payload.reviewedSwapLimit()
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("attempt"))
        val execution = externalExecution()
        whenever(submitDeposit(payload)).thenReturn(ExternalSwapOrderState.DepositSubmissionUnknown)
        whenever(historyInteractor.observeDetails(key.metaAccountId, session.swapId)).thenReturn(flowOf(historyRecord(execution = execution, key = key)))

        val result = interactor.startSwap(payload, visible = flowOf(true)).toList().single() as SwapExecutionProgress.Order

        assertSame(execution, result.execution)
        val order = inOrder(orderInteractor, historyInteractor)
        order.verify(orderInteractor).submitDeposit(
            metaAccountId = 7,
            step = SwapStepReference(swapId = "swap", stepId = "0"),
            attemptId = OrderAttemptId.fromString("attempt"),
            quote = payload.swapQuote,
            reviewedLimit = limit,
            fee = payload.fee.initialSubmissionFee.fee,
        )
        order.verify(historyInteractor).observeDetails(key.metaAccountId, session.swapId)
    }

    @Test
    fun `persisted hash starts tracking while RPC is still pending and never starts a second submission`() = runTest {
        val rpc = CompletableDeferred<ExternalSwapOrderState>()
        val state = MutableStateFlow<ExternalSwapOrderState>(ExternalSwapOrderState.DepositSigning)
        var submissions = 0

        val result = async {
            this@runTest.awaitDepositState(
                observe = { state },
                submit = {
                    submissions++
                    rpc.await()
                }
            )
        }
        runCurrent()
        assertFalse(result.isCompleted)
        state.value = ExternalSwapOrderState.DepositSubmissionUnknown
        runCurrent()
        assertEquals(ExternalSwapOrderState.DepositSubmissionUnknown, result.await())
        assertFalse(rpc.isCompleted)
        rpc.complete(ExternalSwapOrderState.DepositSubmitted)
        runCurrent()
        assertEquals(1, submissions)
    }

    @Test
    fun `background external screen does not register provider visibility`() = runTest {
        val payload = payload(external = true)
        whenever(submitDeposit(payload)).thenReturn(ExternalSwapOrderState.DepositSubmitted)

        assertTrue(interactor.startSwap(payload, visible = flowOf(false)).toList().isEmpty())

        verifyNoInteractions(historyInteractor)
    }

    @Test
    fun `resuming tracking never repeats history preparation or deposit submission`() = runTest {
        val payload = payload(external = true)
        val limit = payload.reviewedSwapLimit()
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("attempt"))
        val execution = externalExecution()
        val visible = MutableStateFlow(true)
        whenever(submitDeposit(payload)).thenReturn(ExternalSwapOrderState.DepositSubmitted)
        whenever(historyInteractor.observeDetails(key.metaAccountId, session.swapId)).thenReturn(flowOf(historyRecord(execution = execution, key = key)))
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
            fee = payload.fee.initialSubmissionFee.fee,
        )
        verify(historyInteractor, times(2)).observeDetails(key.metaAccountId, session.swapId)
        collection.cancelAndJoin()
    }

    @Test
    fun `external submission error after a saved hash continues tracking the same order`() = runTest {
        val payload = payload(external = true)
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("attempt"))
        val execution = externalExecution()
        whenever(submitDeposit(payload)).thenThrowUnsafe(IOException("Node response lost"))
        whenever(orderInteractor.observeState(7, key.attemptId)).thenReturn(flowOf(ExternalSwapOrderState.DepositSubmissionUnknown))
        whenever(historyInteractor.observeDetails(key.metaAccountId, session.swapId)).thenReturn(flowOf(historyRecord(execution = execution, key = key)))

        val result = interactor.startSwap(payload, visible = flowOf(true)).toList().single() as SwapExecutionProgress.Order

        assertSame(execution, result.execution)
        verify(historyInteractor).observeDetails(key.metaAccountId, session.swapId)
    }

    @Test
    fun `lost provider creation response remains pending without starting a tracker`() = runTest {
        val payload = payload(external = true)
        whenever(submitDeposit(payload)).thenThrowUnsafe(IOException("Provider response lost"))
        whenever(orderInteractor.observeState(7, session.orderAttemptId)).thenReturn(flowOf(ExternalSwapOrderState.CreationPending))

        assertEquals(
            listOf(
                SwapExecutionProgress.ReviewOrder(
                    id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap"),
                    reason = SwapExecutionProgress.ReviewOrder.Reason.CREATION_UNKNOWN
                )
            ),
            interactor.startSwap(payload, visible = flowOf(true)).toList()
        )

        verifyNoInteractions(historyInteractor)
    }

    @Test
    fun `cancelled provider request propagates cancellation without a recovery request`() = runTest {
        val payload = payload(external = true)
        val cancellation = CancellationException("Stopped")
        whenever(submitDeposit(payload)).thenThrowUnsafe(cancellation)

        val failure = runCatching { interactor.startSwap(payload, visible = flowOf(true)).toList() }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(cancellation.message, failure?.message)

        verify(orderInteractor, never()).observeState(7, session.orderAttemptId)
        verifyNoInteractions(historyInteractor)
    }

    @Test
    fun `cancelled external signing keeps the same order identity for explicit confirmation`() = runTest {
        val payload = payload(external = true)
        val limit = payload.reviewedSwapLimit()
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("attempt"))
        val execution = externalExecution()
        whenever(submitDeposit(payload)).thenThrowUnsafe(SigningCancelledException()).thenReturn(ExternalSwapOrderState.DepositSubmitted)
        whenever(orderInteractor.observeState(7, key.attemptId)).thenReturn(flowOf(ExternalSwapOrderState.Created))
        whenever(historyInteractor.observeDetails(key.metaAccountId, session.swapId)).thenReturn(flowOf(historyRecord(execution = execution, key = key)))

        assertEquals(
            listOf(SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION),
            interactor.startSwap(payload, visible = flowOf(true)).toList()
        )
        verifyNoInteractions(historyInteractor)
        val result = interactor.startSwap(payload, visible = flowOf(true)).toList().single() as SwapExecutionProgress.Order

        assertSame(execution, result.execution)
        verify(orderInteractor, times(2)).submitDeposit(
            metaAccountId = 7,
            step = SwapStepReference(swapId = "swap", stepId = "0"),
            attemptId = key.attemptId,
            quote = payload.swapQuote,
            reviewedLimit = limit,
            fee = payload.fee.initialSubmissionFee.fee,
        )
    }

    @Test
    fun `recovery observes a signed order without preparing or submitting again`() = runTest {
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("attempt"))
        val execution = externalExecution()
        whenever(orderInteractor.observeState(7, key.attemptId)).thenReturn(flowOf(ExternalSwapOrderState.DepositSubmissionUnknown))
        whenever(historyInteractor.observeDetails(key.metaAccountId, session.swapId)).thenReturn(flowOf(historyRecord(execution = execution, key = key)))

        val result = interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList().single() as SwapExecutionProgress.Order

        assertSame(execution, result.execution)
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
        verify(orderInteractor).observeState(7, key.attemptId)
        verifyNoMoreInteractions(orderInteractor)
    }

    @Test
    fun `recovery during signing waits for the owner without requesting another signature`() = runTest {
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = session.orderAttemptId)
        val execution = externalExecution()
        whenever(orderInteractor.observeState(7, key.attemptId)).thenReturn(
            flowOf(ExternalSwapOrderState.DepositSigning, ExternalSwapOrderState.DepositSubmitted)
        )
        whenever(historyInteractor.observeDetails(key.metaAccountId, session.swapId)).thenReturn(flowOf(historyRecord(execution = execution, key = key)))

        val progress = interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList()

        assertSame(SwapExecutionProgress.Deposit.SIGNING, progress.first())
        assertSame(execution, (progress.last() as SwapExecutionProgress.Order).execution)
        verify(orderInteractor, times(2)).observeState(7, key.attemptId)
        verifyNoMoreInteractions(orderInteractor)
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory)
    }

    @Test
    fun `a superseded order attempt clears the tracked order without showing its replacement`() = runTest {
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = session.orderAttemptId)
        val replacementKey = key.copy(attemptId = OrderAttemptId.fromString("replacement"))
        val saved = historyRecord(execution = externalExecution(), key = key)
        val replacement = historyRecord(execution = externalExecution().copy(orderId = "replacement-order"), key = replacementKey)
        whenever(orderInteractor.observeState(7, key.attemptId)).thenReturn(flowOf(ExternalSwapOrderState.DepositSubmitted))
        whenever(historyInteractor.observeDetails(7, session.swapId)).thenReturn(flowOf(saved, replacement))

        val updates = interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList()

        assertSame(saved, (updates.first() as SwapExecutionProgress.Order).record)
        assertSame(SwapExecutionProgress.OrderMissing, updates.last())
        assertEquals(2, updates.size)
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
        verify(orderInteractor).observeState(7, key.attemptId)
        verifyNoMoreInteractions(orderInteractor)
    }

    @Test
    fun `a different wallet order attempt is never displayed by the current execution`() = runTest {
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = session.orderAttemptId)
        val otherWallet = historyRecord(execution = externalExecution(), key = key.copy(metaAccountId = 8))
        whenever(orderInteractor.observeState(7, key.attemptId)).thenReturn(flowOf(ExternalSwapOrderState.DepositSubmitted))
        whenever(historyInteractor.observeDetails(7, session.swapId)).thenReturn(flowOf(otherWallet))

        val updates = interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList()

        assertEquals(listOf(SwapExecutionProgress.OrderMissing), updates)
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
        verify(orderInteractor).observeState(7, key.attemptId)
        verifyNoMoreInteractions(orderInteractor)
    }

    @Test
    fun `restoring a mixed order preserves the original pair and receipt during a tracking error`() = runTest {
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = session.orderAttemptId)
        val execution = externalExecution().copy(payAsset = asset(1).fullId, receiveAsset = asset(2).fullId)
        val prefix = completedPrefix()
        val saved = historyRecord(execution = execution, key = key, prefix = listOf(prefix)).copy(isTrackingUnavailable = true)
        whenever(orderInteractor.observeState(7, key.attemptId)).thenReturn(flowOf(ExternalSwapOrderState.DepositSubmitted))
        whenever(historyInteractor.observeDetails(7, session.swapId)).thenReturn(flowOf(saved))

        val update = interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList().single() as SwapExecutionProgress.Order

        assertSame(saved, update.record)
        assertTrue(update.record.isTrackingUnavailable)
        assertEquals(asset(0).fullId, update.record.assetIn)
        assertEquals(asset(2).fullId, update.record.assetOut)
        assertEquals(listOf(prefix), update.record.completedOnChainSteps)
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
        verify(orderInteractor).observeState(7, key.attemptId)
        verifyNoMoreInteractions(orderInteractor)
    }

    @Test
    fun `recovery of an unpaid order requires explicit confirmation`() = runTest {
        whenever(wallet.id).thenReturn(8)
        val id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap")
        whenever(continuationInteractor.remainingRoute(id)).thenReturn(SwapRemainingRoute.Unavailable)
        whenever(orderInteractor.observeState(7, session.orderAttemptId)).thenReturn(flowOf(ExternalSwapOrderState.Created))

        assertEquals(
            listOf(SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION),
            interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList()
        )

        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, historyInteractor, showReceivedAssetUseCase)
        verifyNoInteractions(accountRepository, chainRegistry)
    }

    @Test
    fun `recovery without a provider order observes the saved unresolved prefix`() = runTest {
        whenever(orderInteractor.observeState(7, session.orderAttemptId)).thenReturn(flowOf(ExternalSwapOrderState.NotStarted))
        whenever(historyInteractor.observeDetails(7, session.swapId)).thenReturn(flowOf(unresolvedRecord(SwapStepExecution.State.SubmissionUnknown)))

        assertEquals(
            listOf(SwapExecutionProgress.RestoreCheckpoint),
            interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList()
        )

        verify(historyInteractor).observeDetails(7, session.swapId)
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
    }

    @Test
    fun `restored prefix confirmation enables review on the same visible screen`() = runTest {
        val records = MutableStateFlow<SwapHistoryRecord?>(unresolvedRecord(SwapStepExecution.State.OriginExecuted))
        whenever(orderInteractor.observeState(7, session.orderAttemptId)).thenReturn(flowOf(ExternalSwapOrderState.NotStarted))
        whenever(historyInteractor.observeDetails(7, session.swapId)).thenReturn(records)
        val updates = mutableListOf<SwapExecutionProgress>()
        val collection = launch { interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList(updates) }
        runCurrent()
        assertEquals(listOf(SwapExecutionProgress.RestoreCheckpoint), updates)

        val confirmed = pendingRecord()
        records.value = confirmed
        runCurrent()

        val remaining = updates.last() as SwapExecutionProgress.Remaining
        assertSame(confirmed, remaining.route.record)
        assertEquals(asset(1).fullId.withAmount(BigInteger.valueOf(20)), remaining.route.credit)
        assertEquals(SwapExecutionProgress.Remaining.Reason.REVIEW, remaining.reason)
        assertEquals(2, updates.size)
        collection.cancelAndJoin()
        verify(continuationInteractor, never()).review(any(), any())
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
        verify(orderInteractor).observeState(7, session.orderAttemptId)
        verifyNoMoreInteractions(orderInteractor)
    }

    @Test
    fun `restored prefixes without a proven receipt never permit continuation`() = runTest {
        val states = listOf(
            SwapStepExecution.State.SubmissionUnknown,
            SwapStepExecution.State.AwaitingExecution,
            SwapStepExecution.State.OriginExecuted,
            SwapStepExecution.State.NotSubmitted,
        )
        whenever(orderInteractor.observeState(7, session.orderAttemptId)).thenReturn(flowOf(ExternalSwapOrderState.NotStarted))
        whenever(historyInteractor.observeDetails(7, session.swapId)).thenReturn(flowOf(*states.map(::unresolvedRecord).toTypedArray()))

        val updates = interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList()

        assertEquals(states.map { SwapExecutionProgress.RestoreCheckpoint }, updates)
        verify(continuationInteractor, never()).review(any(), any())
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
    }

    @Test
    fun `restoration emits proven rejection and delivery failure for mixed and pure routes`() = runTest {
        whenever(orderInteractor.observeState(7, session.orderAttemptId)).thenReturn(flowOf(ExternalSwapOrderState.NotStarted))
        for (mixed in listOf(true, false)) {
            for (failure in listOf(SwapStepExecution.State.Failed, SwapStepExecution.State.DeliveryFailed)) {
                val record = unresolvedRecord(failure)
                val saved = if (mixed) record else record.copy(steps = record.steps.dropLast(1))
                whenever(historyInteractor.observeDetails(7, session.swapId)).thenReturn(flowOf(saved))

                val result = interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList().single()
                val recovered = result as SwapExecutionProgress.Recovered
                assertEquals(failure == SwapStepExecution.State.Failed, recovered is SwapExecutionProgress.Recovered.Rejected)
                assertEquals(failure == SwapStepExecution.State.DeliveryFailed, recovered is SwapExecutionProgress.Recovered.DeliveryFailed)
                assertEquals(0, recovered.stepIndex)
                assertSame((saved.steps.first() as SwapHistoryStep.OnChain).execution, recovered.execution)
            }
        }
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
        verify(orderInteractor, times(4)).observeState(7, session.orderAttemptId)
        verifyNoMoreInteractions(orderInteractor)
    }

    @Test
    fun `restoration completes only a fully proven pure on-chain route`() = runTest {
        val saved = pendingRecord().let { it.copy(steps = it.steps.dropLast(1)) }
        whenever(orderInteractor.observeState(7, session.orderAttemptId)).thenReturn(flowOf(ExternalSwapOrderState.NotStarted))
        whenever(historyInteractor.observeDetails(7, session.swapId)).thenReturn(flowOf(saved))

        val recovered = interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList().single()
            as SwapExecutionProgress.Recovered.Completed

        assertEquals(0, recovered.stepIndex)
        assertSame((saved.steps.last() as SwapHistoryStep.OnChain).execution, recovered.execution)
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
    }

    @Test
    fun `a visible unresolved prefix advances to its proven rejection`() = runTest {
        val records = MutableStateFlow<SwapHistoryRecord?>(unresolvedRecord(SwapStepExecution.State.OriginExecuted))
        whenever(orderInteractor.observeState(7, session.orderAttemptId)).thenReturn(flowOf(ExternalSwapOrderState.NotStarted))
        whenever(historyInteractor.observeDetails(7, session.swapId)).thenReturn(records)
        val updates = mutableListOf<SwapExecutionProgress>()
        val collection = launch { interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList(updates) }
        runCurrent()
        assertEquals(listOf(SwapExecutionProgress.RestoreCheckpoint), updates)

        records.value = unresolvedRecord(SwapStepExecution.State.Failed)
        runCurrent()

        assertTrue(updates.last() is SwapExecutionProgress.Recovered.Rejected)
        assertEquals(2, updates.size)
        collection.cancelAndJoin()
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
    }

    @Test
    fun `an unresolved earlier operation or missing transaction identity cannot prove a recovered outcome`() = runTest {
        val unknown = unresolvedRecord(SwapStepExecution.State.SubmissionUnknown)
        val failed = (unresolvedRecord(SwapStepExecution.State.Failed).steps.first() as SwapHistoryStep.OnChain)
        val gap = unknown.copy(steps = listOf(unknown.steps.first(), failed, unknown.steps.last()))
        val withoutHash = unknown.copy(steps = listOf(failed.copy(execution = checkNotNull(failed.execution).copy(signedHash = null))))
        whenever(orderInteractor.observeState(7, session.orderAttemptId)).thenReturn(flowOf(ExternalSwapOrderState.NotStarted))
        whenever(historyInteractor.observeDetails(7, session.swapId)).thenReturn(flowOf(gap, withoutHash))

        val updates = interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList()

        assertEquals(List(2) { SwapExecutionProgress.RestoreCheckpoint }, updates)
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
    }

    @Test
    fun `recovered continuation indices are relative to the reviewed suffix`() = runTest {
        val restoringSession = SwapSession(
            swapId = session.swapId,
            orderAttemptId = session.orderAttemptId,
            start = SwapSession.Start.Continue(firstStep = 1, order = SwapSession.Order.New),
        )
        val restoringInteractor = ExternalSwapExecutionInteractor(
            session = restoringSession,
            orderInteractor = orderInteractor,
            historyInteractor = historyInteractor,
            continuationInteractor = continuationInteractor,
            chainStateRepository = chainStateRepository,
        )
        val record = pendingRecord()
        val first = completedPrefix()
        val failure = completedPrefix().copy(execution = checkNotNull(first.execution).copy(state = SwapStepExecution.State.DeliveryFailed))
        val saved = record.copy(steps = listOf(first, failure, record.steps.last()))
        whenever(orderInteractor.observeState(7, session.orderAttemptId)).thenReturn(flowOf(ExternalSwapOrderState.NotStarted))
        whenever(historyInteractor.observeDetails(7, session.swapId)).thenReturn(flowOf(saved))

        val recovered = restoringInteractor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList().single()
            as SwapExecutionProgress.Recovered.DeliveryFailed

        assertEquals(0, recovered.stepIndex)
        assertSame(failure.execution, recovered.execution)
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
    }

    @Test
    fun `restored prefix recovery is collected only while visible and is cancelled with the screen`() = runTest {
        val visible = MutableStateFlow(false)
        val records = MutableStateFlow<SwapHistoryRecord?>(unresolvedRecord(SwapStepExecution.State.OriginExecuted))
        whenever(orderInteractor.observeState(7, session.orderAttemptId)).thenReturn(flowOf(ExternalSwapOrderState.NotStarted))
        whenever(historyInteractor.observeDetails(7, session.swapId)).thenReturn(records)
        val updates = mutableListOf<SwapExecutionProgress>()
        val collection = launch { interactor.restoreProgress(metaAccountId = 7, visible = visible).toList(updates) }
        runCurrent()
        assertEquals(0, records.subscriptionCount.value)
        verifyNoInteractions(historyInteractor)

        visible.value = true
        runCurrent()
        assertEquals(1, records.subscriptionCount.value)
        visible.value = false
        runCurrent()
        assertEquals(0, records.subscriptionCount.value)
        records.value = pendingRecord()
        runCurrent()
        assertEquals(listOf(SwapExecutionProgress.RestoreCheckpoint), updates)

        visible.value = true
        runCurrent()
        assertTrue(updates.last() is SwapExecutionProgress.Remaining)
        collection.cancelAndJoin()
        assertEquals(0, records.subscriptionCount.value)
        verify(historyInteractor, times(2)).observeDetails(7, session.swapId)
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
    }

    @Test
    fun `missing or replaced restored history never offers continuation`() = runTest {
        val saved = pendingRecord()
        val otherWallet = saved.copy(id = saved.id.copy(metaAccountId = 8))
        val otherSwap = saved.copy(id = saved.id.copy(swapId = "other"))
        val replaced = historyRecord(
            execution = externalExecution(),
            key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("replacement")),
        )
        whenever(orderInteractor.observeState(7, session.orderAttemptId)).thenReturn(flowOf(ExternalSwapOrderState.NotStarted))
        whenever(historyInteractor.observeDetails(7, session.swapId)).thenReturn(flowOf(null, otherWallet, otherSwap, replaced))

        val updates = interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList()

        assertEquals(List(4) { SwapExecutionProgress.OrderMissing }, updates)
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
    }

    @Test
    fun `restoring an interrupted order creation accepts only the reviewed previous pending attempt`() = runTest {
        val previous = OrderAttemptId.fromString("previous")
        val restoringSession = SwapSession(
            swapId = session.swapId,
            orderAttemptId = session.orderAttemptId,
            start = SwapSession.Start.Continue(firstStep = 1, order = SwapSession.Order.Interrupted(previous)),
        )
        val restoringInteractor = ExternalSwapExecutionInteractor(
            session = restoringSession,
            orderInteractor = orderInteractor,
            historyInteractor = historyInteractor,
            continuationInteractor = continuationInteractor,
            chainStateRepository = chainStateRepository,
        )
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = previous)
        val saved = pendingRecord()
        val external = saved.steps.last() as SwapHistoryStep.ExchangerA
        val pending = external.copy(
            attempts = listOf(
                SwapHistoryStep.ExchangerA.OrderAttempt(attemptIndex = 0, key = key, state = ExternalSwapHistoryState.CreationPending)
            )
        )
        val record = saved.copy(steps = listOf(saved.steps.first(), pending))
        val signed = historyRecord(execution = externalExecution(), key = key, prefix = listOf(completedPrefix()))
        whenever(orderInteractor.observeState(7, session.orderAttemptId)).thenReturn(flowOf(ExternalSwapOrderState.NotStarted))
        whenever(historyInteractor.observeDetails(7, session.swapId)).thenReturn(flowOf(record, signed))

        val updates = restoringInteractor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList()

        val review = updates.first() as SwapExecutionProgress.Remaining
        assertSame(record, review.route.record)
        assertEquals(SwapExecutionProgress.Remaining.Reason.CREATION_UNKNOWN, review.reason)
        assertSame(SwapExecutionProgress.OrderMissing, updates.last())
        verify(continuationInteractor, never()).review(any(), any())
        verify(orderInteractor).observeState(7, session.orderAttemptId)
        verifyNoMoreInteractions(orderInteractor)
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
    }

    @Test
    fun `overlapping starts cannot execute until the current execution is cancelled`() = runTest {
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

        whenever(swapService.swap(payload.fee, executionObserver)).thenReturn(flowOf(SwapProgress.Done))

        assertEquals(listOf(SwapExecutionProgress.Result.Completed), interactor.startSwap(payload, visible = flowOf(true)).toList())
        verify(preparationInteractor, times(2)).prepare("swap", 7, payload.swapQuote, payload.fee, payload.slippage)
        verify(swapService, times(2)).swap(payload.fee, executionObserver)
    }

    @Test
    fun `collector failure escapes unchanged and releases execution for an explicit start`() = runTest {
        val payload = payload(edges = 2, segments = 2)
        val progress = SwapProgress.StepStarted(mock(SwapProgressStep::class.java))
        val error = IOException("Collector failed")
        val received = mutableListOf<SwapExecutionProgress>()
        whenever(swapService.isDeepSwapAllowed(7)).thenReturn(true)
        whenever(executionJournalFactory.create("swap", 7)).thenReturn(executionObserver)
        whenever(swapService.swap(payload.fee, executionObserver)).thenReturn(flowOf(progress))

        val result = runCatching {
            interactor.startSwap(payload, visible = flowOf(true)).collect {
                received += it
                throw error
            }
        }

        assertSame(error, result.exceptionOrNull())
        assertSame(progress.step, (received.single() as SwapExecutionProgress.Transaction.Started).step)
        whenever(swapService.swap(payload.fee, executionObserver)).thenReturn(flowOf(SwapProgress.Done))

        assertEquals(listOf(SwapExecutionProgress.Result.Completed), interactor.startSwap(payload, visible = flowOf(true)).toList())
        verify(preparationInteractor, times(2)).prepare("swap", 7, payload.swapQuote, payload.fee, payload.slippage)
        verify(swapService, times(2)).swap(payload.fee, executionObserver)
    }

    @Test
    fun `cancellation in swap failure propagates for single and tracked routes`() = runTest {
        val cancellation = CancellationException("Stopped")
        val step = mock(SwapProgressStep::class.java)
        whenever(swapService.isDeepSwapAllowed(7)).thenReturn(true)
        whenever(executionJournalFactory.create("swap", 7)).thenReturn(executionObserver)

        listOf(payload(), payload(edges = 2, segments = 2)).forEach { payload ->
            whenever(swapService.swap(payload.fee, executionObserver)).thenReturn(
                flowOf(SwapProgress.Failure(error = cancellation, attemptedStep = step))
            )

            val result = runCatching { interactor.startSwap(payload, visible = flowOf(true)).toList() }

            assertSame(cancellation, result.exceptionOrNull())
        }

        verifyNoInteractions(showReceivedAssetUseCase)
    }

    @Test
    fun `confirm and execution both keep a signed transport failure unknown`() = runTest {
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

        val tracked = payload(edges = 2, segments = 2)
        whenever(swapService.swap(tracked.fee, executionObserver)).thenReturn(
            flowOf(
                SwapProgress.StepStarted(step),
                SwapProgress.TransactionTracked(step = step, transaction = transaction),
                SwapProgress.Failure(error = error, attemptedStep = step, transaction = transaction)
            )
        )
        val updates = interactor.startSwap(tracked, visible = flowOf(true)).toList()
        val failure = updates.last() as SwapExecutionProgress.TransactionFailed

        assertSame(step, (updates.first() as SwapExecutionProgress.Transaction.Started).step)
        assertSame(transaction, (updates[1] as SwapExecutionProgress.Transaction.Tracked).transaction)
        assertSame(transaction, failure.transaction)
        assertSame(step, failure.step)
        assertSame(error, failure.failure.error)
        assertEquals(result.stage, failure.failure.stage)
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

    @Test
    fun `a changed simulation setting blocks a stale quote before the real on-chain prefix`() = runTest {
        val original = payload(edges = 2, segments = 2, external = true, simulation = ChangeNowSimulation.COMPLETED)

        val result = interactor.startSwap(original, visible = flowOf(true)).toList().single() as SwapExecutionProgress.Result.Failed

        assertEquals(FailureStage.BEFORE_SUBMISSION, result.stage)
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory, orderInteractor)
    }

    @Test
    fun `a simulated order resumes provider polling without a signed hash or deposit estimate`() = runTest {
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = session.orderAttemptId)
        val execution = externalExecution().copy(
            orderId = "simulated0123456789abcd",
            actualPayAmount = null,
            depositTxHash = null,
            signedHash = null,
            status = ExternalSwapExecution.Status.AWAITING_DEPOSIT,
            depositState = ExternalSwapExecution.DepositState.Simulated,
        )
        whenever(orderInteractor.observeState(7, key.attemptId)).thenReturn(flowOf(ExternalSwapOrderState.Simulated))
        whenever(historyInteractor.observeDetails(key.metaAccountId, session.swapId)).thenReturn(flowOf(historyRecord(execution = execution, key = key)))

        val result = interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList().single() as SwapExecutionProgress.Order

        assertSame(execution, result.execution)
        verifyNoInteractions(chainStateRepository, preparationInteractor, swapService, executionJournalFactory, showReceivedAssetUseCase)
        verify(orderInteractor).observeState(7, key.attemptId)
        verifyNoMoreInteractions(orderInteractor)
    }

    @Test
    fun `a mixed swap executes only the prefix before funding the final step of the original swap`() = runTest {
        checkMixedSwap(ChangeNowSimulation.DISABLED, ExternalSwapOrderState.DepositSubmitted)
    }

    @Test
    fun `a simulated ChangeNOW step still executes the on-chain prefix and waits for its receipt`() = runTest {
        checkMixedSwap(ChangeNowSimulation.COMPLETED, ExternalSwapOrderState.Simulated)
    }

    private suspend fun checkMixedSwap(simulation: ChangeNowSimulation, orderState: ExternalSwapOrderState) {
        whenever(debugSettings.changeNowSimulation()).thenReturn(simulation)
        val original = payload(edges = 2, segments = 2, external = true, simulation = simulation)
        val deposit = payload(external = true, firstAsset = 1, simulation = simulation)
        val id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap")
        val step = SwapStepReference(swapId = "swap", stepId = "1")
        val start = SwapSession.Start.Continue(firstStep = 1, order = SwapSession.Order.New)
        val afterReceipt = SwapSession(swapId = "swap", orderAttemptId = session.orderAttemptId, start = start)
        val review = SwapContinuationReview(payload = deposit, session = afterReceipt)
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = session.orderAttemptId)
        val execution = externalExecution().copy(
            orderId = if (simulation == ChangeNowSimulation.DISABLED) "order" else "simulated0123456789abcd",
            payAsset = asset(1).fullId,
            receiveAsset = asset(2).fullId,
            payAmount = BigDecimal("0.2"),
            actualPayAmount = BigDecimal("0.2"),
            signedHash = if (simulation == ChangeNowSimulation.DISABLED) "signed-deposit" else null,
            depositTxHash = if (simulation == ChangeNowSimulation.DISABLED) "provider-deposit" else null,
        )
        val prefix = completedPrefix()
        val record = historyRecord(execution = execution, key = key, prefix = listOf(prefix))
        whenever(swapService.isDeepSwapAllowed(7)).thenReturn(true)
        whenever(executionJournalFactory.create("swap", 7, requireFinality = true)).thenReturn(executionObserver)
        whenever(swapService.swap(any(), eq<SwapExecutionObserver>(executionObserver))).thenAnswer {
            val prefix = it.getArgument<SwapFee>(0)
            assertEquals(original.fee.route.dropLast(1), prefix.route)
            assertEquals(original.fee.segments.dropLast(1), prefix.segments)
            assertSame(original.fee.intermediateSegmentFeesInAssetIn, prefix.intermediateSegmentFeesInAssetIn)
            flowOf(SwapProgress.Done)
        }
        whenever(continuationInteractor.review(eq(id), any())).thenReturn(Result.success(review))
        whenever(continuationInteractor.acceptsDeposit(original, deposit)).thenReturn(true)
        whenever(
            orderInteractor.submitDeposit(7, step, session.orderAttemptId, deposit.swapQuote, deposit.reviewedSwapLimit(), deposit.fee.initialSubmissionFee.fee)
        ).thenReturn(orderState)
        whenever(historyInteractor.observeDetails(key.metaAccountId, session.swapId)).thenReturn(flowOf(record))

        val updates = interactor.startSwap(original, visible = flowOf(true)).toList()

        assertEquals(2, updates.size)
        assertSame(SwapExecutionProgress.Deposit.PREPARING, updates.first())
        val result = updates.last() as SwapExecutionProgress.Order

        assertSame(execution, result.execution)
        assertSame(record, result.record)
        assertEquals(asset(0).fullId, result.record.assetIn)
        assertEquals(asset(2).fullId, result.record.assetOut)
        assertEquals(listOf(prefix), result.record.completedOnChainSteps)
        val completed = result.record.completedOnChainSteps.single()
        assertEquals(BigInteger.TEN, completed.execution?.actualSpentAmountInPlanks)
        assertEquals(SwapStepExecution.State.Completed(BigInteger.valueOf(20)), completed.execution?.state)
        val order = inOrder(preparationInteractor, swapService, continuationInteractor, orderInteractor)
        order.verify(preparationInteractor).prepare("swap", 7, original.swapQuote, original.fee, original.slippage)
        order.verify(swapService).swap(any(), eq<SwapExecutionObserver>(executionObserver))
        order.verify(continuationInteractor).review(eq(id), any())
        order.verify(orderInteractor).submitDeposit(
            metaAccountId = 7,
            step = step,
            attemptId = session.orderAttemptId,
            quote = deposit.swapQuote,
            reviewedLimit = deposit.reviewedSwapLimit(),
            fee = deposit.fee.initialSubmissionFee.fee
        )
        verifyNoInteractions(showReceivedAssetUseCase)
    }

    @Test
    fun `an unconfirmed transfer never requests the external quote or order`() = runTest {
        val id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap")
        whenever(continuationInteractor.remainingRoute(id)).thenReturn(SwapRemainingRoute.Unavailable)
        val original = payload(edges = 2, segments = 2, external = true)
        val step = mock(SwapProgressStep::class.java)
        val transaction = SwapSubmittedTransaction(chainId = "chain", hash = "signed", failedOnChain = false)
        val failure = SwapProgress.Failure(error = IOException(), attemptedStep = step, transaction = transaction)
        whenever(swapService.isDeepSwapAllowed(7)).thenReturn(true)
        whenever(executionJournalFactory.create("swap", 7, requireFinality = true)).thenReturn(executionObserver)
        whenever(swapService.swap(any(), eq<SwapExecutionObserver>(executionObserver))).thenReturn(flowOf(failure))

        val result = interactor.startSwap(original, visible = flowOf(true)).toList().single() as SwapExecutionProgress.TransactionFailed

        assertEquals(FailureStage.UNKNOWN, result.failure.stage)
        assertSame(failure.error, result.failure.error)
        assertSame(failure.attemptedStep, result.step)
        assertSame(failure.transaction, result.transaction)
        verify(continuationInteractor, never()).review(any(), any())
        verifyNoInteractions(orderInteractor, historyInteractor)
    }

    @Test
    fun `failed requote preserves the location and never creates an order`() = runTest {
        val original = payload(edges = 2, segments = 2, external = true)
        val id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap")
        val credit = asset(1).fullId.withAmount(BigInteger.TEN)
        whenever(swapService.isDeepSwapAllowed(7)).thenReturn(true)
        whenever(executionJournalFactory.create("swap", 7, requireFinality = true)).thenReturn(executionObserver)
        whenever(swapService.swap(any(), eq<SwapExecutionObserver>(executionObserver))).thenReturn(flowOf(SwapProgress.Done))
        whenever(continuationInteractor.review(eq(id), any())).thenReturn(Result.failure(IOException()))
        val remaining = SwapRemainingRoute.Available(record = pendingRecord(), credit = credit)
        whenever(continuationInteractor.remainingRoute(id)).thenReturn(remaining)

        val updates = interactor.startSwap(original, visible = flowOf(true)).toList()

        assertEquals(2, updates.size)
        assertSame(SwapExecutionProgress.Deposit.PREPARING, updates.first())
        val result = updates.last() as SwapExecutionProgress.Remaining

        assertEquals(id, result.id)
        assertEquals(credit, result.route.credit)
        verifyNoInteractions(orderInteractor, historyInteractor)
    }

    @Test
    fun `restoring after the prefix offers review without executing any step`() = runTest {
        val record = pendingRecord()
        val credit = asset(1).fullId.withAmount(BigInteger.valueOf(20))
        whenever(orderInteractor.observeState(7, session.orderAttemptId)).thenReturn(flowOf(ExternalSwapOrderState.NotStarted))
        whenever(historyInteractor.observeDetails(7, session.swapId)).thenReturn(flowOf(record))

        val result = interactor.restoreProgress(metaAccountId = 7, visible = flowOf(true)).toList().single() as SwapExecutionProgress.Remaining

        assertEquals(credit, result.route.credit)
        verifyNoInteractions(preparationInteractor, swapService, executionJournalFactory)
        verify(orderInteractor).observeState(7, session.orderAttemptId)
        verifyNoMoreInteractions(orderInteractor)
    }

    private suspend fun submitDeposit(payload: SwapPayload): ExternalSwapOrderState = orderInteractor.submitDeposit(
        metaAccountId = 7,
        step = SwapStepReference(swapId = "swap", stepId = "0"),
        attemptId = OrderAttemptId.fromString("attempt"),
        quote = payload.swapQuote,
        reviewedLimit = payload.reviewedSwapLimit(),
        fee = payload.fee.initialSubmissionFee.fee,
    )

    private fun externalExecution() = ExternalSwapExecution(
        orderId = "order",
        payAsset = asset(0).fullId,
        receiveAsset = asset(1).fullId,
        payAmount = BigDecimal("0.1"),
        expectedReceiveAmount = BigDecimal("0.2"),
        actualPayAmount = BigDecimal("0.1"),
        actualReceiveAmount = null,
        refundAmount = null,
        depositAddress = "deposit",
        payoutAddress = "recipient",
        refundAddress = "refund",
        signedHash = "signed-deposit",
        depositTxHash = "provider-deposit",
        payoutTxHash = null,
        refundTxHash = null,
        status = ExternalSwapExecution.Status.CONFIRMING,
        pollAfterSeconds = null,
        updatedAt = null,
        depositState = ExternalSwapExecution.DepositState.Submitted,
    )

    private fun pendingRecord(): SwapHistoryRecord {
        val execution = externalExecution().copy(payAsset = asset(1).fullId, receiveAsset = asset(2).fullId)
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = session.orderAttemptId)
        val record = historyRecord(execution = execution, key = key)
        val unpaid = (record.steps.last() as SwapHistoryStep.ExchangerA).copy(attempts = emptyList())
        return record.copy(steps = listOf(completedPrefix(), unpaid))
    }

    private fun unresolvedRecord(state: SwapStepExecution.State): SwapHistoryRecord {
        val record = pendingRecord()
        val prefix = completedPrefix()
        val unresolved = prefix.copy(execution = checkNotNull(prefix.execution).copy(state = state))
        return record.copy(steps = listOf(unresolved, record.steps.last()))
    }

    private fun historyRecord(
        execution: ExternalSwapExecution,
        key: OrderAttemptKey,
        prefix: List<SwapHistoryStep.OnChain> = emptyList(),
    ): SwapHistoryRecord {
        val external = SwapHistoryStep.ExchangerA(
            route = listOf(
                SwapHistoryStep.RouteEdge(
                    exchangeType = SwapExchangeType.EXCHANGER_A,
                    assetIn = historyAsset(execution.payAsset.assetId),
                    assetOut = historyAsset(execution.receiveAsset.assetId),
                    poolId = null,
                )
            ),
            attempts = listOf(
                SwapHistoryStep.ExchangerA.OrderAttempt(
                    attemptIndex = 0,
                    key = key,
                    state = ExternalSwapHistoryState.Created(execution),
                )
            ),
        )
        return SwapHistoryRecord(
            id = SwapHistoryItemId(metaAccountId = key.metaAccountId, swapId = session.swapId),
            amountIn = BigDecimal("0.1"),
            estimatedAmountOut = BigDecimal("0.2"),
            createdAt = 1,
            steps = prefix + external,
        )
    }

    private fun completedPrefix() = SwapHistoryStep.OnChain(
        route = listOf(
            SwapHistoryStep.RouteEdge(
                exchangeType = SwapExchangeType.HYDRATION,
                assetIn = historyAsset(0),
                assetOut = historyAsset(1),
                poolId = null,
            )
        ),
        execution = SwapStepExecution(
            chainId = "chain",
            createdAt = 1,
            signedHash = "prefix-hash",
            blockHash = "prefix-block",
            state = SwapStepExecution.State.Completed(BigInteger.valueOf(20)),
            actualSpentAmountInPlanks = BigInteger.TEN,
        )
    )

    private fun historyAsset(id: Int): SwapHistoryStep.Asset {
        val chainAsset = asset(id)
        return SwapHistoryStep.Asset(id = chainAsset.fullId, chainAsset = chainAsset)
    }

    private fun evmDepositFee() = EvmFee(
        gasLimit = 21_000.toBigInteger(),
        gasPricing = GasPricing.Eip1559.fromBaseFee(BigInteger.TEN, BigInteger.ONE),
        submissionOrigin = SubmissionOrigin.singleOrigin(ByteArray(20) { 7 }),
        asset = asset(0).copy(type = Chain.Asset.Type.EvmNative),
    )

    private fun payload(
        edges: Int = 1,
        segments: Int = 1,
        external: Boolean = false,
        firstAsset: Int = 0,
        simulation: ChangeNowSimulation = ChangeNowSimulation.DISABLED,
        receiveChainId: String = "chain",
        evmFee: EvmFee? = null,
    ): SwapPayload {
        val lastAsset = firstAsset + edges
        val assets = (firstAsset..lastAsset).map { id ->
            val asset = if (id == firstAsset && evmFee != null) evmFee.asset else asset(id)
            if (id == lastAsset) asset.copy(chainId = receiveChainId) else asset
        }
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
        val submissionFee = evmFee ?: SubstrateFee(amount = BigInteger.ONE, submissionOrigin = origin, asset = assets.first())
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
                path = route.map { edge ->
                    QuotedEdge(
                        quotedAmount = BigInteger.TEN,
                        quote = BigInteger.valueOf(20),
                        edge = edge,
                        simulation = if (edge.exchangeType == SwapExchangeType.EXCHANGER_A) simulation else ChangeNowSimulation.DISABLED,
                    )
                },
                roughFeeEstimation = PathRoughFeeEstimation.zero(),
                netAmountOut = BigInteger.valueOf(20),
                requestedAmount = BigInteger.TEN,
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
