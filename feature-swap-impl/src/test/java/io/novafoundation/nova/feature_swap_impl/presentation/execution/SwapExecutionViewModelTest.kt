package io.novafoundation.nova.feature_swap_impl.presentation.execution

import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.lifecycle.Observer
import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.common.mixin.api.ValidationFailureUi
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.CopyValueMixin
import io.novafoundation.nova.common.utils.Event
import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.common.utils.Fraction.Companion.percents
import io.novafoundation.nova.common.utils.formatting.formatPercents
import io.novafoundation.nova.common.validation.DefaultFailureLevel
import io.novafoundation.nova.common.validation.Validation
import io.novafoundation.nova.common.validation.ValidationExecutor
import io.novafoundation.nova.common.validation.ValidationStatus
import io.novafoundation.nova.common.validation.ValidationSystem
import io.novafoundation.nova.common.view.bottomSheet.description.DescriptionBottomSheetLauncher
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapDirectionParcel
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapEntryPoint
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeeAmountPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapQuotePayload
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapExecutionInteractor
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapDustCheckFee
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationFailure
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.common.analytics.SwapExecutionAnalytics
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapConfirmationDetailsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapPartModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageStatus
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.model.SwapConfirmationDetailsModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.SwapFeeFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.SwapFeeLoaderMixin
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapBreakdownPayload
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapContinuationLoader
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationLoader
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapState
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionButton
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionOutcome
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionProgressModel
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionProgressModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionProgressModel.Summary
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionRecipient
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState.Status
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.model.FeeDisplay
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.model.FeeModel
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.model.FeeStatus
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.v2.FeeLoaderMixinV2
import io.novafoundation.nova.feature_wallet_api.presentation.model.AssetPayload
import io.novafoundation.nova.feature_wallet_api.presentation.model.fullChainAssetId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.argThat
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.test_shared.whenever
import java.math.BigInteger
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

@OptIn(ExperimentalCoroutinesApi::class)
class SwapExecutionViewModelTest {

    private val operationLoader = mock(SwapOperationLoader::class.java)

    private val continuationLoader = mock(SwapContinuationLoader::class.java)

    private val executionInteractor = mock(SwapExecutionInteractor::class.java)

    private val progressFormatter = mock(SwapExecutionProgressFormatter::class.java)

    private val validationExecutor = ValidationExecutor()

    private val copyValueMixin = mock(CopyValueMixin::class.java)

    private val externalActions = mock(ExternalActions.Presentation::class.java)

    private val swapFeeFormatter = mock(SwapFeeFormatter::class.java)

    private val resourceManager = mock(ResourceManager::class.java)

    private val router = mock(SwapRouter::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val feeLoaderMixinFactory = mock(FeeLoaderMixinV2.Factory::class.java)

    private val confirmationDetailsFormatter = mock(SwapConfirmationDetailsFormatter::class.java)

    private val descriptionBottomSheetLauncher = mock(DescriptionBottomSheetLauncher::class.java)

    private val executionAnalytics = mock(SwapExecutionAnalytics::class.java)

    private val termsFactory = SwapExecutionTerms.Factory(
        feeLoaderMixinFactory = feeLoaderMixinFactory,
        swapFeeFormatter = swapFeeFormatter,
        chainRegistry = chainRegistry,
        confirmationDetailsFormatter = confirmationDetailsFormatter
    )

    private val quote = mock(SwapQuote::class.java)

    private val fee = mock(SwapFee::class.java)

    private val dustCheckFee = SwapDustCheckFee.MaxFeeWithMargin(amount = BigInteger.TEN)

    private val state = SwapState(quote = quote, fee = fee, slippage = Fraction.ZERO, dustCheckFee = dustCheckFee)

    private val pay = AssetPayload(chainId = "hub", chainAssetId = 0)

    private val receive = AssetPayload(chainId = "bittensor", chainAssetId = 0)

    private val operation = SwapOperationPayload(
        metaAccountId = 7,
        quote = SwapQuotePayload(
            assetIn = pay,
            assetOut = receive,
            amountIn = BigInteger.TEN,
            amountOut = BigInteger.ONE,
            requestedAmount = BigInteger.TEN,
            priceImpact = 0.0,
            direction = SwapDirectionParcel.SPECIFIED_IN,
            route = emptyList(),
            roughFeeIn = BigInteger.ZERO,
            roughFeeOut = BigInteger.ZERO,
            executionMillis = null,
            executionBufferMillis = 0,
        ),
        slippage = 0.01,
        fee = SwapFeePayload(
            segments = emptyList(),
            intermediateFees = SwapFeeAmountPayload(asset = pay, amount = BigInteger.ZERO),
            maxAdditionalDeduction = BigInteger.ZERO,
        ),
        returnToTab = true,
    )

    private val preparing = SwapExecutionProgressModel(title = "Preparing")

    private val restoring = SwapExecutionProgressModel(title = "Restoring", summary = Summary.Hidden)

    private val missing = SwapExecutionProgressModel(
        title = "Missing",
        primaryButton = SwapExecutionButton(label = "Close", action = Action.Close),
        canClose = true,
    )

    private val awaitingConfirmation = SwapExecutionProgressModel(
        title = "Confirm deposit",
        primaryButton = SwapExecutionButton(label = "Confirm", action = Action.Confirm),
        canClose = true,
    )

    @Suppress("UNCHECKED_CAST")
    private val feeMixin = mock(FeeLoaderMixinV2.Presentation::class.java) as SwapFeeLoaderMixin

    @Before
    fun setup() {
        val mainThread = Thread.currentThread()
        ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()

            // Always returning true would hide LiveData.setValue calls from a background thread.
            override fun isMainThread() = Thread.currentThread() === mainThread
        })
        whenever(operationLoader.state(any())).thenReturn(flowOf(state))
        whenever(feeLoaderMixinFactory.create<SwapFee, FeeDisplay>(any(), any(), any(), any(), any())).thenReturn(feeMixin)
        whenever(progressFormatter.preparing(restoring = false)).thenReturn(preparing)
        whenever(progressFormatter.preparing(restoring = true)).thenReturn(restoring)
        whenever(progressFormatter.missing()).thenReturn(missing)
        whenever(progressFormatter.deposit(SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION)).thenReturn(awaitingConfirmation)
        whenever(executionInteractor.startSwap(any(), any())).thenReturn(flowOf(SwapExecutionProgress.OrderMissing))
        whenever(executionInteractor.restoreProgress(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any()))
            .thenReturn(flowOf(SwapExecutionProgress.OrderMissing))
    }

    @After
    fun teardown() {
        ArchTaskExecutor.getInstance().setDelegate(null)
    }

    @Test
    fun `restored screens observe saved execution without starting another swap`() = runTest {
        for (status in listOf(Status.RUNNING, Status.COMPLETED, Status.FAILED)) {
            withViewModel(status = status) { viewModel ->
                viewModel.progress.first { it === missing }
                repeat(3) { assertSame(missing, viewModel.progress.first()) }
                assertEquals(status, viewModel.saveExecutionState().status)
                assertEquals("known-hash", viewModel.saveExecutionState().transactionHash)
            }
        }
        verify(progressFormatter, times(3)).preparing(restoring = true)
        verify(executionInteractor, times(3)).restoreProgress(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any())
        verify(executionInteractor, never()).startSwap(any(), any())
        verifyNoInteractions(operationLoader)
    }

    @Test
    fun `only local information opens the full value sheet`() = runTest {
        val chain = mock(Chain::class.java)
        val type = ExternalActions.Type.Extrinsic("hash")
        whenever(resourceManager.getString(R.string.common_transaction_id)).thenReturn("Transaction ID")

        withViewModel(status = Status.RUNNING) { viewModel ->
            viewModel.progress.first { it === missing }
            viewModel.partRowClicked(SwapHistoryDetailsModel.Action.CopyExchangeId("order-id"))
            runCurrent()
            verify(copyValueMixin).copyValue("order-id")

            viewModel.partRowClicked(SwapHistoryDetailsModel.Action.External(type = type, chain = chain))
            runCurrent()
            verifyNoInteractions(descriptionBottomSheetLauncher, executionAnalytics)

            viewModel.partRowClicked(SwapHistoryDetailsModel.Action.Info(title = R.string.common_transaction_id, value = "hash"))
            runCurrent()
            verify(descriptionBottomSheetLauncher).launchDescriptionBottomSheet("Transaction ID", "hash")
        }
    }

    @Test
    fun `part route only opens while the order is displayed`() = runTest {
        val route = SwapBreakdownPayload.History(swapId = "swap", firstStep = 1, lastStep = 1)
        val part = mock(SwapPartModel::class.java)
        whenever(part.breakdown).thenReturn(route)
        val shown = SwapExecutionProgressModel(title = "Waiting", parts = listOf(part))
        val updates = MutableStateFlow<SwapExecutionProgress>(mock(SwapExecutionProgress.Order::class.java))
        whenever(progressFormatter.order(any(), eq(operation), anyLong(), anyLong())).thenReturn(shown)
        whenever(executionInteractor.restoreProgress(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any())).thenReturn(updates)

        withViewModel(status = Status.RUNNING) { viewModel ->
            viewModel.progress.first { it === shown }
            viewModel.partRouteClicked(route.copy(firstStep = 0))
            verifyNoInteractions(router, executionAnalytics)
            viewModel.partRouteClicked(route)
            updates.value = SwapExecutionProgress.OrderMissing
            viewModel.progress.first { it === missing }
            viewModel.partRouteClicked(route)
            verify(router).openSwapRoute(route)
        }
    }

    @Test
    fun `recipient actions use the full payout address and the receiving network and clear with the details`() = runTest {
        val address = "0x1234567890abcdef1234567890abcdef12345678"
        val chain: Chain = mock(Chain::class.java)
        val details = mock(SwapExecutionProgressModel.Details::class.java)
        val order = mock(SwapExecutionProgress.Order::class.java)
        val shown = SwapExecutionProgressModel(title = "Waiting", summary = details)
        val updates = MutableStateFlow<SwapExecutionProgress>(order)
        whenever(details.recipient).thenReturn(SwapExecutionRecipient(address = address, primary = "Wallet", secondary = "0x12…5678", icon = null))
        val chains = MutableStateFlow(mapOf(receive.chainId to chain))
        whenever(chainRegistry.chainsById).thenReturn(chains)
        whenever(progressFormatter.order(any(), eq(operation), anyLong(), anyLong())).thenReturn(shown)
        whenever(executionInteractor.restoreProgress(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any())).thenReturn(updates)

        withViewModel(status = Status.RUNNING) { viewModel ->
            viewModel.progress.first { it === shown }
            viewModel.recipientClicked()
            runCurrent()
            verifyNoInteractions(copyValueMixin)

            chains.value = emptyMap()
            viewModel.recipientClicked()
            runCurrent()

            updates.value = SwapExecutionProgress.OrderMissing
            viewModel.progress.first { it === missing }
            viewModel.recipientClicked()
            runCurrent()

            verify(externalActions).showExternalActions(
                argThat { type -> type is ExternalActions.Type.Address && type.address == address },
                eq(chain),
            )
            verify(copyValueMixin).copyValue(address)
            verify(executionInteractor, never()).startSwap(any(), any())
            verifyNoInteractions(router)
        }
    }

    @Test
    fun `restoring a transaction displays the saved outcome without new execution or analytics`() = runTest {
        val outcome = SwapExecutionProgressModel(title = "Recovered")
        whenever(executionInteractor.restoreProgress(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any()))
            .thenReturn(flowOf(SwapExecutionProgress.RestoreCheckpoint))
        whenever(progressFormatter.outcome(eq(state), any())).thenReturn(outcome)

        for (status in listOf(Status.RUNNING, Status.COMPLETED, Status.DELIVERY_FAILED)) {
            withViewModel(status = status) { viewModel ->
                viewModel.progress.first { it === outcome }
                val checkpoint = viewModel.saveExecutionState()
                assertEquals(status, checkpoint.status)
                assertEquals("known-hash", checkpoint.transactionHash)
                verify(progressFormatter).outcome(state, checkpoint)
            }
        }
        verify(executionInteractor, never()).startSwap(any(), any())
        verifyNoInteractions(executionAnalytics)
    }

    @Test
    fun `proven recovered results replace a running checkpoint without replaying analytics or execution`() = runTest {
        val first = mock(SwapFee.SwapSegment::class.java)
        val second = mock(SwapFee.SwapSegment::class.java)
        val failed = mock(AtomicSwapOperation::class.java)
        whenever(fee.segments).thenReturn(listOf(first, second))
        whenever(second.operation).thenReturn(failed)
        val outcome = SwapExecutionProgressModel(
            title = "Recovered result",
            primaryButton = SwapExecutionButton(label = "Close", action = Action.Close),
            canClose = true,
        )
        whenever(progressFormatter.outcome(eq(state), any())).thenReturn(outcome)
        val execution = SwapStepExecution(
            chainId = "recovered-chain",
            createdAt = 1,
            signedHash = "recovered-hash",
            blockHash = "recovered-block",
            state = SwapStepExecution.State.Failed,
        )
        val results = listOf(
            SwapExecutionProgress.Recovered.Rejected(stepIndex = 1, execution = execution) to Status.FAILED,
            SwapExecutionProgress.Recovered.DeliveryFailed(
                stepIndex = 1,
                execution = execution.copy(state = SwapStepExecution.State.DeliveryFailed)
            ) to Status.DELIVERY_FAILED,
            SwapExecutionProgress.Recovered.Completed(
                stepIndex = 1,
                execution = execution.copy(state = SwapStepExecution.State.Completed(BigInteger.ONE))
            ) to Status.COMPLETED,
        )
        for ((update, expected) in results) {
            whenever(executionInteractor.restoreProgress(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any()))
                .thenReturn(flowOf(update))
            withViewModel(status = Status.RUNNING) { viewModel ->
                viewModel.progress.first { it === outcome }
                val checkpoint = viewModel.saveExecutionState()
                assertEquals(expected, checkpoint.status)
                assertEquals(1, checkpoint.stepIndex)
                assertEquals(execution.chainId, checkpoint.transactionChainId)
                assertEquals(execution.signedHash, checkpoint.transactionHash)
                verify(progressFormatter).outcome(state, checkpoint)
                viewModel.actionClicked(Action.Retry)
                verify(router, never()).openRetrySwap(any())
            }
        }
        verify(executionInteractor, never()).startSwap(any(), any())
        verifyNoInteractions(executionAnalytics)
    }

    @Test
    fun `retry after restoring a rejected second step opens only the failed operation`() = runTest {
        val first = mock(SwapFee.SwapSegment::class.java)
        val second = mock(SwapFee.SwapSegment::class.java)
        val failed = mock(AtomicSwapOperation::class.java)
        val intermediate = FullChainAssetId(chainId = "intermediate", assetId = 1)
        val limit = SwapLimit.SpecifiedOut(amountOut = BigInteger.TWO, amountInQuote = BigInteger.TEN, amountInMax = BigInteger.TEN)
        whenever(fee.segments).thenReturn(listOf(first, second))
        whenever(second.operation).thenReturn(failed)
        whenever(failed.assetIn).thenReturn(intermediate)
        whenever(failed.assetOut).thenReturn(receive.fullChainAssetId)
        whenever(failed.estimatedSwapLimit).thenReturn(limit)
        val outcome = SwapExecutionProgressModel(
            title = "Failed",
            primaryButton = SwapExecutionButton(label = "Retry", action = Action.Retry)
        )
        whenever(executionInteractor.restoreProgress(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any()))
            .thenReturn(flowOf(SwapExecutionProgress.RestoreCheckpoint))
        whenever(progressFormatter.outcome(eq(state), any())).thenReturn(outcome)

        withViewModel(
            status = Status.FAILED,
            stepIndex = 1
        ) { viewModel ->
            viewModel.progress.first { it === outcome }
            viewModel.actionClicked(Action.Retry)

            verify(router).openRetrySwap(
                argThat { payload ->
                    payload.assetIn.fullChainAssetId == intermediate && payload.assetOut.fullChainAssetId == receive.fullChainAssetId &&
                        payload.direction == SwapDirectionParcel.SPECIFIED_OUT && payload.amount == limit.amountOut &&
                        payload.metaAccountId == operation.metaAccountId && payload.source == SwapEntryPoint.RETRY
                }
            )
            verify(executionInteractor, never()).startSwap(any(), any())
            verifyNoInteractions(executionAnalytics)
        }
    }

    @Test
    fun `the reviewed plan is shown while the first operation is loading`() = runTest {
        val stages = listOf(SwapStageModel(title = "ChangeNOW", status = SwapStageStatus.UPCOMING))
        val planned = SwapExecutionProgressModel(title = "Preparing", stages = stages)
        whenever(progressFormatter.preparing(restoring = false)).thenReturn(planned)
        val reviewed = mock(SwapConfirmationDetailsModel::class.java)
        whenever(confirmationDetailsFormatter.formatReviewed(operation)).thenReturn(reviewed)
        val loaded = CompletableDeferred<SwapState>()
        whenever(operationLoader.state(any())).thenReturn(flow { emit(loaded.await()) })

        withViewModel(status = Status.NEW) { viewModel ->
            assertEquals(stages, viewModel.progress.value.stages)
            assertSame(reviewed, viewModel.confirmationDetailsFlow.first())
            verify(executionInteractor, never()).startSwap(any(), any())

            loaded.complete(state)
            viewModel.progress.first { it === missing }
            verify(executionInteractor).startSwap(any(), any())
        }
    }

    @Test
    fun `unpaid deposit review is shown on start and restore without sending analytics`() = runTest {
        val review = SwapExecutionProgress.ReviewOrder(
            id = SwapHistoryItemId(metaAccountId = operation.metaAccountId, swapId = "swap"),
            reason = SwapExecutionProgress.ReviewOrder.Reason.UNPAID
        )
        whenever(progressFormatter.reviewOrder(review)).thenReturn(awaitingConfirmation)
        whenever(executionInteractor.startSwap(any(), any())).thenReturn(flowOf(review))
        whenever(executionInteractor.restoreProgress(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any())).thenReturn(flowOf(review))

        withViewModel(status = Status.NEW) { viewModel ->
            viewModel.progress.first { it === awaitingConfirmation }
        }
        withViewModel(status = Status.RUNNING) { viewModel ->
            viewModel.progress.first { it === awaitingConfirmation }
        }
        verifyNoInteractions(executionAnalytics)
    }

    @Test
    fun `new execution starts once using the loaded confirmed terms`() = runTest {
        withViewModel(status = Status.NEW) { viewModel ->
            viewModel.progress.first { it === missing }
            repeat(3) { assertSame(missing, viewModel.progress.first()) }
            verify(executionInteractor).startSwap(
                argThat { payload ->
                    payload.metaAccountId == operation.metaAccountId && payload.swapQuote === quote && payload.fee === fee &&
                        payload.slippage == state.slippage && payload.dustCheckFee == dustCheckFee
                },
                any()
            )
            verify(executionInteractor, never()).restoreProgress(anyLong(), any())
            verify(operationLoader).state(any())
        }
    }

    @Test
    fun `a fee loaded during preparation is available for explicit confirmation without another fee update`() = runTest {
        val statuses = MutableStateFlow<FeeStatus<SwapFee, FeeDisplay>>(FeeStatus.Loading(visibleDuringProgress = true))
        val display = FeeDisplay(title = "1 DOT", subtitle = null)
        val loaded = FeeStatus.Loaded(FeeModel(fee = fee, display = display))
        whenever(feeMixin.fee).thenReturn(statuses)
        val signing = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val updates = flow<SwapExecutionProgress> {
            signing.complete(Unit)
            cancelled.await()
            emit(SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION)
        }
        whenever(executionInteractor.startSwap(any(), any())).thenReturn(updates)

        withViewModel(status = Status.NEW) { viewModel ->
            signing.await()
            statuses.value = loaded
            assertSame(loaded, viewModel.reviewedFeeStatus)

            cancelled.complete(Unit)
            viewModel.progress.first { it === awaitingConfirmation }
            assertSame(loaded, viewModel.reviewedFeeStatus)
        }
    }

    @Test
    fun `confirm validates pending deposit once before starting it with the validated terms`() = runTest {
        val validationStarted = CompletableDeferred<SwapPayload>()
        val releaseValidation = CompletableDeferred<Unit>()
        val validations = AtomicInteger()
        val validation = object : Validation<SwapPayload, SwapValidationFailure> {
            override suspend fun validate(value: SwapPayload): ValidationStatus<SwapValidationFailure> {
                validations.incrementAndGet()
                validationStarted.complete(value)
                releaseValidation.await()
                return ValidationStatus.Valid()
            }
        }
        val validationSystem = ValidationSystem(validation = validation)
        whenever(executionInteractor.validationSystem(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any())).thenReturn(validationSystem)
        whenever(executionInteractor.restoreProgress(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any())).thenReturn(
            flowOf(SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION)
        )
        withViewModel(status = Status.RUNNING) { viewModel ->
            viewModel.progress.first { it === awaitingConfirmation }
            viewModel.actionClicked(Action.Confirm)
            val validated = validationStarted.await()
            viewModel.actionClicked(Action.Confirm)
            assertEquals(1, validations.get())
            verify(executionInteractor, never()).startSwap(any(), any())
            releaseValidation.complete(Unit)
            viewModel.progress.first { it === missing }
            verify(executionInteractor).validationSystem(operation.metaAccountId, emptySet())
            verify(executionInteractor).startSwap(eq(validated), any())
            verifyNoInteractions(router)
        }
    }

    @Test
    fun `failed validation leaves the pending order available without starting another payment`() = runTest {
        val validated = CompletableDeferred<Unit>()
        val validation = object : Validation<SwapPayload, SwapValidationFailure> {
            override suspend fun validate(value: SwapPayload): ValidationStatus<SwapValidationFailure> {
                validated.complete(Unit)
                throw IllegalStateException("Validation data unavailable")
            }
        }
        val validationSystem = ValidationSystem(validation = validation)
        whenever(executionInteractor.validationSystem(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any())).thenReturn(validationSystem)
        whenever(executionInteractor.restoreProgress(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any())).thenReturn(
            flowOf(SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION)
        )
        withViewModel(status = Status.RUNNING) { viewModel ->
            viewModel.progress.first { it === awaitingConfirmation }
            val error = CompletableDeferred<String>()
            val observer = androidx.lifecycle.Observer<io.novafoundation.nova.common.utils.Event<String>> { event ->
                error.complete(event.peekContent())
            }
            viewModel.errorLiveData.observeForever(observer)
            try {
                viewModel.actionClicked(Action.Confirm)
                validated.await()
                assertEquals("Validation data unavailable", error.await())
                assertSame(awaitingConfirmation, viewModel.progress.value)
                verify(executionInteractor, never()).startSwap(any(), any())
            } finally {
                viewModel.errorLiveData.removeObserver(observer)
            }
        }
    }

    @Test
    fun `back waits for confirmation and a later result closes once without another deposit`() = runTest {
        val order = mock(SwapExecutionProgress.Order::class.java)
        val completedOrder = mock(SwapExecutionProgress.Order::class.java)
        val waiting = SwapExecutionProgressModel(title = "Waiting")
        val completed = SwapExecutionProgressModel(
            title = "Completed",
            header = SwapExecutionOutcome.COMPLETED,
            primaryButton = SwapExecutionButton(label = "Done", action = Action.Close),
            secondaryButton = SwapExecutionButton(label = "View", action = Action.ViewToken),
            canClose = true,
        )
        val updates = MutableStateFlow<SwapExecutionProgress>(order)
        whenever(progressFormatter.order(any(), eq(operation), anyLong(), anyLong())).thenReturn(waiting, completed)
        whenever(executionInteractor.restoreProgress(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any())).thenReturn(updates)

        withViewModel(status = Status.RUNNING) { viewModel ->
            viewModel.progress.first { it === waiting }
            val depositStart = requireNotNull(viewModel.saveExecutionState().depositStartedAt)
            viewModel.backClicked()
            viewModel.actionClicked(Action.Close)
            verifyNoInteractions(router)

            updates.value = completedOrder
            viewModel.progress.first { it === completed }
            assertEquals(depositStart, viewModel.saveExecutionState().depositStartedAt)
            viewModel.actionClicked(Action.ViewToken)
            verify(router).openAssetDetails(receive)
            viewModel.backClicked()
            viewModel.actionClicked(Action.Close)
            verify(router).finishSwap(returnToTab = operation.returnToTab)
            verify(executionInteractor, never()).startSwap(any(), any())
        }
    }

    @Test
    fun `a tracking error opens the same swap in history once without repeating the deposit`() = runTest {
        val order = mock(SwapExecutionProgress.Order::class.java)
        val id = SwapHistoryItemId(metaAccountId = operation.metaAccountId, swapId = "swap")
        val action = Action.ShowHistory(id)
        val button = SwapExecutionButton(label = "History", action = action)
        val unavailable = SwapExecutionProgressModel(title = "Status unavailable", primaryButton = button)
        whenever(progressFormatter.order(any(), eq(operation), anyLong(), anyLong())).thenReturn(unavailable)
        whenever(executionInteractor.restoreProgress(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any()))
            .thenReturn(flowOf(order))

        withViewModel(status = Status.RUNNING) { viewModel ->
            viewModel.progress.first { it === unavailable }
            viewModel.actionClicked(Action.Confirm)
            viewModel.actionClicked(Action.Retry)
            viewModel.actionClicked(action)
            viewModel.actionClicked(action)
            verify(router).showSwapInHistory(id)
            verify(router, never()).openRetrySwap(any())
            verify(executionInteractor, never()).startSwap(any(), any())
        }
    }

    @Test
    fun `retry opens a new swap form while confirm actions outside the pending state are ignored`() = runTest {
        val order = mock(SwapExecutionProgress.Order::class.java)
        val retry = SwapExecutionProgressModel(title = "Expired", primaryButton = SwapExecutionButton(label = "Retry", action = Action.Retry), canClose = true)
        whenever(progressFormatter.order(any(), eq(operation), anyLong(), anyLong())).thenReturn(retry)
        whenever(executionInteractor.restoreProgress(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any()))
            .thenReturn(flowOf(order))
        withViewModel(status = Status.RUNNING) { viewModel ->
            viewModel.progress.first { it === retry }
            viewModel.actionClicked(Action.Confirm)
            viewModel.actionClicked(Action.Retry)
            verify(router).openRetrySwap(
                argThat { payload ->
                    payload.assetIn === pay && payload.assetOut === receive && payload.amount == operation.quote.requestedAmount &&
                        payload.direction == operation.quote.direction && payload.source == SwapEntryPoint.RETRY &&
                        payload.metaAccountId == operation.metaAccountId && payload.slippage == operation.slippage
                }
            )
            verify(executionInteractor, never()).startSwap(any(), any())
            verify(executionInteractor, never()).validationSystem(anyLong(), any())
        }
    }

    @Test
    fun `late warning proceed revalidates conditions and leaves result close available`() = runTest {
        val validations = AtomicInteger()
        val validationSystem = highPriceImpactValidation(validations)
        whenever(executionInteractor.validationSystem(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any())).thenReturn(validationSystem)
        whenever(executionInteractor.restoreProgress(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any()))
            .thenReturn(flowOf(SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION))
        withViewModel(status = Status.RUNNING) { viewModel ->
            viewModel.progress.first { it === awaitingConfirmation }
            val warning = CompletableDeferred<ValidationFailureUi.Custom>()
            val observer = Observer<Event<ValidationFailureUi>> { event -> warning.complete(event.peekContent() as ValidationFailureUi.Custom) }
            viewModel.validationFailureEvent.observeForever(observer)
            try {
                viewModel.actionClicked(Action.Confirm)
                val dialog = warning.await()
                runCurrent()
                assertEquals(1, validations.get())
                verify(executionInteractor, never()).startSwap(any(), any())

                checkNotNull(dialog.payload.okAction).action()
                viewModel.progress.first { it === missing }
                assertEquals(2, validations.get())
                verify(executionInteractor).startSwap(any(), any())

                viewModel.actionClicked(Action.Close)
                verify(router).finishSwap(returnToTab = operation.returnToTab)
            } finally {
                viewModel.validationFailureEvent.removeObserver(observer)
            }
        }
    }

    @Test
    fun `late warning proceed permits another confirm after signature cancellation returns to pending`() = runTest {
        val validations = AtomicInteger()
        val validationSystem = highPriceImpactValidation(validations)
        val submissions = AtomicInteger()
        val firstSubmission = CompletableDeferred<Unit>()
        val updates = flow<SwapExecutionProgress> {
            if (submissions.incrementAndGet() == 1) {
                firstSubmission.complete(Unit)
                emit(SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION)
            } else {
                emit(SwapExecutionProgress.OrderMissing)
            }
        }
        whenever(executionInteractor.validationSystem(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any())).thenReturn(validationSystem)
        whenever(executionInteractor.restoreProgress(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any()))
            .thenReturn(flowOf(SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION))
        whenever(executionInteractor.startSwap(any(), any())).thenReturn(updates)
        withViewModel(status = Status.RUNNING) { viewModel ->
            viewModel.progress.first { it === awaitingConfirmation }
            val warning = CompletableDeferred<ValidationFailureUi.Custom>()
            val observer = Observer<Event<ValidationFailureUi>> { event -> warning.complete(event.peekContent() as ValidationFailureUi.Custom) }
            viewModel.validationFailureEvent.observeForever(observer)
            try {
                viewModel.actionClicked(Action.Confirm)
                val dialog = warning.await()
                runCurrent()
                checkNotNull(dialog.payload.okAction).action()
                firstSubmission.await()
                viewModel.progress.first { it === awaitingConfirmation }
                runCurrent()
                assertEquals(2, validations.get())

                viewModel.actionClicked(Action.Confirm)
                viewModel.progress.first { it === missing }
                assertEquals(3, validations.get())
                assertEquals(2, submissions.get())
                verify(executionInteractor, times(2)).startSwap(any(), any())
                verifyNoInteractions(router)
            } finally {
                viewModel.validationFailureEvent.removeObserver(observer)
            }
        }
    }

    @Test
    fun `late warning proceed cannot start payment after the screen closes`() = runTest {
        val validations = AtomicInteger()
        val validationSystem = highPriceImpactValidation(validations)
        whenever(executionInteractor.validationSystem(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any())).thenReturn(validationSystem)
        whenever(executionInteractor.restoreProgress(org.mockito.ArgumentMatchers.eq(operation.metaAccountId), any()))
            .thenReturn(flowOf(SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION))
        withViewModel(status = Status.RUNNING) { viewModel ->
            viewModel.progress.first { it === awaitingConfirmation }
            val warning = CompletableDeferred<ValidationFailureUi.Custom>()
            val observer = Observer<Event<ValidationFailureUi>> { event -> warning.complete(event.peekContent() as ValidationFailureUi.Custom) }
            viewModel.validationFailureEvent.observeForever(observer)
            try {
                viewModel.actionClicked(Action.Confirm)
                val dialog = warning.await()
                runCurrent()
                viewModel.backClicked()
                verify(router).finishSwap(returnToTab = operation.returnToTab)

                checkNotNull(dialog.payload.okAction).action()
                runCurrent()
                verify(executionInteractor, never()).startSwap(any(), any())
            } finally {
                viewModel.validationFailureEvent.removeObserver(observer)
            }
        }
    }

    private fun highPriceImpactValidation(validations: AtomicInteger): ValidationSystem<SwapPayload, SwapValidationFailure> {
        val warning = SwapValidationFailure.HighPriceImpact(priceImpact = 25.percents)
        whenever(resourceManager.getString(R.string.high_price_impact_detacted_title, warning.priceImpact.formatPercents())).thenReturn("High price impact")
        whenever(resourceManager.getString(R.string.high_price_impact_detacted_message)).thenReturn("Confirm the price impact")
        whenever(resourceManager.getString(R.string.common_proceed)).thenReturn("Proceed")
        whenever(resourceManager.getString(R.string.common_cancel)).thenReturn("Cancel")
        val validation = object : Validation<SwapPayload, SwapValidationFailure> {
            override suspend fun validate(value: SwapPayload): ValidationStatus<SwapValidationFailure> {
                return if (validations.incrementAndGet() == 1) {
                    ValidationStatus.NotValid(level = DefaultFailureLevel.ERROR, reason = warning)
                } else {
                    ValidationStatus.Valid()
                }
            }
        }
        return ValidationSystem(validation = validation)
    }

    private suspend fun TestScope.withViewModel(
        status: Status,
        stepIndex: Int = 0,
        block: suspend (SwapExecutionViewModel) -> Unit,
    ) {
        // Validation resumes from Dispatchers.Default. An unconfined Main would continue on that worker and race with the clicks below.
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val savedState = if (status == Status.NEW) {
            SwapExecutionSavedState(status = status)
        } else {
            SwapExecutionSavedState(status = status, stepIndex = stepIndex, transactionChainId = "hub", transactionHash = "known-hash")
        }
        val viewModel = SwapExecutionViewModel(
            operationLoader = operationLoader,
            continuationLoader = continuationLoader,
            operationPayload = operation,
            executionInteractor = executionInteractor,
            progressFormatter = progressFormatter,
            validationExecutor = validationExecutor,
            copyValueMixin = copyValueMixin,
            savedState = savedState,
            externalActions = externalActions,
            resourceManager = resourceManager,
            router = router,
            chainRegistry = chainRegistry,
            termsFactory = termsFactory,
            descriptionBottomSheetLauncher = descriptionBottomSheetLauncher,
            executionAnalytics = executionAnalytics,
        )
        try {
            // Let init run up to its first suspension, as it does with Main.immediate in the app.
            runCurrent()
            block(viewModel)
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }
}
