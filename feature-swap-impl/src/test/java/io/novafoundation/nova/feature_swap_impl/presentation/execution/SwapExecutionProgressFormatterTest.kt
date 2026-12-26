package io.novafoundation.nova.feature_swap_impl.presentation.execution

import io.novafoundation.nova.common.data.network.AppLinksProvider
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.common.view.ExecutionTimerView
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationDisplayData
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapQuotePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapRouteEdgePayload
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRepeat
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapRemainingRoute
import io.novafoundation.nova.feature_swap_impl.domain.swap.DelayedSwapDepositException
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Result.FailureStage
import io.novafoundation.nova.feature_swap_impl.domain.swap.WatchOnlySwapOrderException
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapCompletedOperationsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapCompletedOperationsModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapPartModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapRecordAssetsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageStatus
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.SwapRouteModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapState
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Content
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Stage
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionOutcome
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionProgressModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionRecipient
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState.Status
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapProgressModel
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapProgressModel.StepStatus
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetIdWithAmount
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.model.FeeDisplay
import io.novafoundation.nova.feature_wallet_api.presentation.model.AssetPayload
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetsView
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.whenever
import java.math.BigDecimal
import java.math.BigInteger
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

class SwapExecutionProgressFormatterTest {

    private val recipient = SwapExecutionRecipient(address = "recipient", primary = "Wallet", secondary = "recipient · TAO", icon = null)

    private val resourceManager = mock(ResourceManager::class.java) { it.arguments.firstOrNull()?.toString() }

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val externalFormatter = mock(ExternalSwapExecutionFormatter::class.java)

    private val formattedAmounts = mutableListOf<BigDecimal>()

    private var tokenText: String? = null

    private val tokenFormatter = object : TokenFormatter {

        override fun formatToken(amount: BigDecimal, token: TokenSymbol, config: TokenConfig): CharSequence {
            formattedAmounts += amount
            val number = amount.stripTrailingZeros().toPlainString()
            return tokenText ?: if (config.includeAssetTicker) "$number ${token.value}" else number
        }
    }

    private val onChainFormatter = OnChainSwapExecutionFormatter(
        resourceManager = resourceManager,
        chainRegistry = chainRegistry,
        tokenFormatter = tokenFormatter,
    )

    private val assetsFormatter = mock(SwapRecordAssetsFormatter::class.java)

    private val completedOperationsFormatter = mock(SwapCompletedOperationsFormatter::class.java)

    private val planFormatter = mock(SwapExecutionPlanFormatter::class.java)

    private val appLinksProvider = mock(AppLinksProvider::class.java).apply {
        whenever(changeNowSupportUrl).thenReturn("https://support.test")
    }

    private val formatter = SwapExecutionProgressFormatter(
        planFormatter = planFormatter,
        completedOperationsFormatter = completedOperationsFormatter,
        resourceManager = resourceManager,
        chainRegistry = chainRegistry,
        externalFormatter = externalFormatter,
        assetsFormatter = assetsFormatter,
        onChainFormatter = onChainFormatter,
        tokenFormatter = tokenFormatter,
        appLinksProvider = appLinksProvider,
    )

    private val assets = mock(SwapAssetsView.Model::class.java)

    private val route = SwapRouteModel(stops = emptyList())

    @Test
    fun `live and restored outcomes distinguish rejected delivery and unknown transactions`() = runTest {
        val fee = mock(SwapFee::class.java)
        val quote = mock(SwapQuote::class.java)
        val state = SwapState(quote = quote, fee = fee, slippage = Fraction.ZERO)
        val asset = mock(Chain.Asset::class.java)
        val chain = mock(Chain::class.java)
        whenever(asset.precision).thenReturn(6.asPrecision())
        whenever(asset.symbol).thenReturn(TokenSymbol("DOT"))
        whenever(chain.name).thenReturn("Asset Hub")
        whenever(chain.assetsById).thenReturn(mapOf(0 to asset))
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(mapOf("hub" to chain)))
        val amount = ChainAssetIdWithAmount(chainAssetId = FullChainAssetId(chainId = "hub", assetId = 0), amount = BigInteger.TEN)
        val display = AtomicOperationDisplayData.Exchange(from = amount, to = amount, providerName = "Provider")
        val operation = mock(AtomicSwapOperation::class.java)
        val netFlow = mock(SwapFee.SwapSegment.SegmentNetFlow::class.java)
        val segment = mock(SwapFee.SwapSegment::class.java)
        whenever(segment.operation).thenReturn(operation)
        whenever(segment.netFlow).thenReturn(netFlow)
        whenever(operation.constructDisplayData(netFlow)).thenReturn(display)
        whenever(fee.segments).thenReturn(listOf(segment, segment, segment))
        val checkpoint = SwapExecutionSavedState(
            status = Status.FAILED,
            stepIndex = 1,
            at = 123L,
            reason = "Rejected",
            transactionChainId = "hub",
            transactionHash = "hash",
        )

        val rejected = formatter.outcome(state, checkpoint)
        val deliveryFailed = formatter.outcome(state, checkpoint.copy(status = Status.DELIVERY_FAILED, reason = "Delivery failed"))
        val recoveredDeliveryFailed = formatter.outcome(state, checkpoint.copy(status = Status.DELIVERY_FAILED, reason = null))
        val unknown = formatter.outcome(state, checkpoint.copy(status = Status.RUNNING))

        assertEquals(Action.Retry, rejected.primaryButton?.action)
        assertEquals("Rejected", rejected.progress)
        assertEquals(Action.Close, deliveryFailed.primaryButton?.action)
        assertEquals("Delivery failed", deliveryFailed.progress)
        assertEquals(Action.Close, recoveredDeliveryFailed.primaryButton?.action)
        assertEquals(R.string.swap_history_delivery_failed.toString(), recoveredDeliveryFailed.progress)
        assertEquals(Action.Close, unknown.primaryButton?.action)
        assertEquals(R.string.swap_execution_interrupted.toString(), unknown.progress)
        assertEquals(listOf(StepStatus.COMPLETED, StepStatus.UNKNOWN, StepStatus.PENDING), unknown.steps.map { it.status })
        assertEquals(listOf(false, true, false), unknown.steps.map { it.hasTransaction })
        assertEquals(StepStatus.FAILED, rejected.steps[1].status)
    }

    @Test
    fun `a simulated retry without usable amounts closes instead of opening support`() {
        val model = ExternalSwapExecutionModel(
            exchangeId = "order-id",
            assets = assets,
            rate = "1",
            executedRate = null,
            route = route,
            fee = FeeDisplay(title = "0", subtitle = null),
            recipient = recipient,
            executionTime = null,
            content = Content.Result(
                outcome = SwapExecutionOutcome.REFUNDED,
                date = null,
                message = "Simulated refund",
                action = ExternalSwapExecutionModel.Action.Retry,
                transaction = null,
            ),
            isSimulated = true,
        )

        val result = formatter.external(model)

        assertEquals(Action.Close, result.primaryButton?.action)
    }

    @Test
    fun `preparing does not expose close or an unavailable order`() {
        val planned = listOf(SwapStageModel(title = "ChangeNOW", status = SwapStageStatus.UPCOMING))
        whenever(planFormatter.preparing()).thenReturn(planned)

        val model = formatter.preparing()

        assertEquals(planned, model.stages)
        assertSame(ExecutionTimerView.State.Indeterminate, model.timer)
        assertTrue(model.shimmer)
        assertTrue(model.keepScreenOn)
        assertFalse(model.canClose)
        assertNull(model.primaryButton)
        assertEquals(R.string.swap_execution_preparing.toString(), model.progress)
        assertTrue(model.showOperationDetails)
        assertTrue(model.showReviewedTerms)

        val restored = formatter.preparing(restoring = true)
        assertTrue(restored.stages.isEmpty())
        assertFalse(restored.showOperationDetails)
        assertFalse(restored.showReviewedTerms)
    }

    @Test
    fun `the current operation stays active until execution advances`() {
        val active = listOf(SwapStageModel(title = "Swap", status = SwapStageStatus.ACTIVE))
        val completed = listOf(SwapStageModel(title = "Swap", status = SwapStageStatus.COMPLETED))
        whenever(planFormatter.inProgress(0)).thenReturn(active)
        whenever(planFormatter.completed()).thenReturn(completed)

        val step = SwapProgressModel.InProgress(stepIndex = 0, stepDescription = "Swap", remainingTime = null, operationsLabel = "1 of 1")
        val result = SwapProgressModel.Completed(at = "now", operationsLabel = "Done")

        assertEquals(active, formatter.onChain(step).stages)
        assertEquals(completed, formatter.onChain(result).stages)
    }

    @Test
    fun `a retryable pre-submission error confirms the same operation and can also close`() {
        val retryable = formatter.deposit(SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION)
        val terminal = formatter.deposit(SwapExecutionProgress.Deposit.BLOCKED)

        assertEquals(Action.Confirm, retryable.primaryButton?.action)
        assertEquals(Action.Close, retryable.secondaryButton?.action)
        assertEquals(Action.Close, terminal.primaryButton?.action)
        assertNull(terminal.secondaryButton)
        assertTrue(retryable.canClose)
        assertTrue(terminal.canClose)
        assertEquals(R.string.common_confirm.toString(), retryable.title)
        assertNull(retryable.timer)
        assertTrue(retryable.showOperationDetails)
    }

    @Test
    fun `a lost execution status does not claim failure or allow another deposit`() {
        val model = formatter.interrupted()

        assertEquals(R.string.swap_execution_unknown_title.toString(), model.title)
        assertNull(model.timer)
        assertEquals(Action.Close, model.primaryButton?.action)
        assertNull(model.secondaryButton)
    }

    @Test
    fun `an interrupted on-chain operation offers done without retry`() {
        val model = formatter.onChain(SwapProgressModel.Interrupted(reason = "Unknown outcome", at = "now", steps = emptyList()))

        assertEquals(Action.Close, model.primaryButton?.action)
        assertSame(ExecutionTimerView.State.Error, model.timer)
        assertFalse(model.showCloseIcon)
        assertNull(model.resultIcon)
        assertEquals(R.color.text_warning, model.titleColor)
    }

    @Test
    fun `on-chain retry follows the model eligibility`() {
        for (canRetry in listOf(true, false)) {
            val failed = SwapProgressModel.Failed(reason = "Failed", at = "now", steps = emptyList(), canRetry = canRetry)
            val model = formatter.onChain(failed)

            assertEquals(if (canRetry) Action.Retry else Action.Close, model.primaryButton?.action)
            assertTrue(model.errorBackground)
            assertEquals("Failed", model.progress)
        }
    }

    @Test
    fun `deposit signing keeps the screen open and following provider stages allow close`() {
        for (stage in Stage.values()) {
            val running = Content.Running(stage = stage, progress = "1 of 3", message = "Sending", countdown = 3.seconds, stages = emptyList())
            val model = formatter.external(externalModel(running))

            assertEquals(stage != Stage.DEPOSIT, model.canClose)
            assertEquals(stage == Stage.DEPOSIT, model.keepScreenOn)
            assertNull(model.primaryButton)
            assertEquals(if (stage == Stage.DEPOSIT) null else Action.Close, model.secondaryButton?.action)
            assertFalse(model.showCloseIcon)
            assertNull(model.resultIcon)
            assertFalse(model.showBack)
            assertTrue(model.showOperationDetails)
            assertEquals("0.01 DOT", model.details?.fee?.title)
            assertSame(assets, model.details?.assets)
            assertSame(recipient, model.details?.recipient)
        }
    }

    @Test
    fun `an estimated deposit keeps the original countdown`() {
        val deposit = Content.Running(
            stage = Stage.DEPOSIT,
            progress = "1 of 3",
            message = "Sending",
            countdown = 3.seconds,
            stages = emptyList(),
        )

        val model = formatter.external(externalModel(deposit))

        val timer = model.timer as ExecutionTimerView.State.CountdownTimer
        assertEquals(3.seconds, timer.duration)
        assertTrue(timer.indeterminateOnFinish)
    }

    @Test
    fun `a provider acknowledged deposit offers close without cluttering the timeline with transaction hashes`() {
        val running = Content.Running(
            stage = Stage.DEPOSIT,
            progress = "Waiting",
            message = "Deposit received",
            countdown = null,
            stages = emptyList(),
            canClose = true,
        )
        val external = externalModel(content = running, signedHash = "signed-hash", providerHash = "provider-hash")
        val model = formatter.external(external)

        assertTrue(model.canClose)
        assertFalse(model.keepScreenOn)
        assertEquals(Action.Close, model.secondaryButton?.action)
        assertSame(ExecutionTimerView.State.Indeterminate, model.timer)
        assertNull(model.transaction)
        assertNull(model.providerTransaction)
        assertEquals(R.string.swap_external_continues.toString(), model.message)
        assertEquals(R.string.swap_external_can_close.toString(), model.title)
    }

    @Test
    fun `completed operations are separate from the three active provider stages`() {
        val parts = List(2) { mock(SwapPartModel::class.java) }
        val stages = listOf(
            SwapStageModel(title = "Deposit", status = SwapStageStatus.COMPLETED),
            SwapStageModel(title = "Confirmation", status = SwapStageStatus.ACTIVE),
            SwapStageModel(title = "Payout", status = SwapStageStatus.UPCOMING),
        )
        val running = Content.Running(
            stage = Stage.CONFIRMATION,
            progress = "2 of 3",
            message = "Confirming",
            countdown = null,
            stages = stages,
        )

        val model = formatter.external(externalModel(content = running, parts = parts))

        assertSame(ExecutionTimerView.State.Indeterminate, model.timer)
        assertSame(parts, model.parts)
        assertEquals(stages, model.stages)
        assertTrue(model.steps.isEmpty())
        assertEquals("2 of 3", model.progress)
    }

    @Test
    fun `lost tracking gives a history exit and keeps the deposit reference without a retry`() {
        val id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap")
        val running = Content.Running(
            stage = Stage.DEPOSIT,
            progress = "Waiting",
            message = "Checking deposit",
            countdown = null,
            stages = emptyList(),
            action = ExternalSwapExecutionModel.Action.ShowHistory(id),
        )
        val external = externalModel(content = running, signedHash = "signed", trackingUnavailable = true)
        val model = formatter.external(external)

        assertFalse(model.canClose)
        assertFalse(model.keepScreenOn)
        assertEquals(Action.ShowHistory(id), model.primaryButton?.action)
        assertNull(model.secondaryButton)
        assertEquals("signed", model.transaction)
        assertEquals(R.string.swap_tracking_unavailable.toString(), model.warning)
        assertNull(model.message)
        assertNull(model.timer)
        assertEquals(R.string.swap_execution_unknown_title.toString(), model.title)
    }

    @Test
    fun `only failed and held provider results show the exchange id above the details`() {
        SwapExecutionOutcome.entries.forEach { outcome ->
            val result = Content.Result(
                outcome = outcome,
                date = null,
                message = null,
                action = ExternalSwapExecutionModel.Action.Close,
                transaction = null,
            )

            val model = formatter.external(externalModel(result))

            val needsSupport = outcome in setOf(SwapExecutionOutcome.FAILED, SwapExecutionOutcome.ON_HOLD)
            assertEquals(if (needsSupport) "order-id" else null, model.supportExchangeId)
            assertEquals(if (needsSupport) null else "order-id", model.detailsExchangeId)
        }
    }

    @Test
    fun `on hold presents a dated warning with support and close without a retry`() {
        val hold = Content.Result(
            outcome = SwapExecutionOutcome.ON_HOLD,
            date = "today",
            message = "Verification",
            action = ExternalSwapExecutionModel.Action.ContactSupport,
            transaction = null,
        )
        val model = formatter.external(externalModel(hold))

        assertTrue(model.canClose)
        assertTrue(model.showCloseIcon)
        assertFalse(model.keepScreenOn)
        assertNull(model.timer)
        assertEquals(R.string.swap_history_on_hold.toString(), model.title)
        assertTrue(model.showAttention)
        assertNull(model.resultIcon)
        assertEquals(R.color.text_warning, model.titleColor)
        assertEquals("Verification", model.progress)
        assertEquals("today", model.subtitle)
        assertTrue(model.primaryButton?.action is Action.ContactSupport)
        assertNull(model.secondaryButton)
    }

    @Test
    fun `lost tracking while on hold keeps support and offers history without a retry`() {
        val id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap")
        val hold = Content.Result(
            outcome = SwapExecutionOutcome.ON_HOLD,
            date = null,
            message = "Verification",
            action = ExternalSwapExecutionModel.Action.ContactSupport,
            transaction = null,
            historyAction = ExternalSwapExecutionModel.Action.ShowHistory(id),
        )
        val model = formatter.external(externalModel(hold, trackingUnavailable = true))

        assertTrue(model.primaryButton?.action is Action.ContactSupport)
        assertEquals(Action.ShowHistory(id), model.secondaryButton?.action)
        assertEquals(R.string.swap_tracking_unavailable.toString(), model.warning)
    }

    @Test
    fun `completed provider result displays actual amounts and a token action with done`() {
        val result = Content.Result(
            outcome = SwapExecutionOutcome.COMPLETED,
            date = "now",
            message = null,
            action = ExternalSwapExecutionModel.Action.ViewToken(label = "View TAO"),
            transaction = null,
        )
        val model = formatter.external(externalModel(result))

        assertSame(assets, model.details?.assets)
        assertTrue(model.showOperationDetails)
        assertEquals("0.01 DOT", model.details?.fee?.title)
        assertEquals("actual rate", model.details?.rate)
        assertTrue(model.showCloseIcon)
        assertEquals(Action.Close, model.primaryButton?.action)
        assertEquals(Action.ViewToken, model.secondaryButton?.action)
        assertNull(model.details?.recipient)
        assertNull(model.details?.executionTime)
        assertEquals(SwapExecutionOutcome.COMPLETED, model.header)
        assertEquals(R.drawable.ic_swap_result_success, model.resultIcon)
        assertTrue(model.stages.isEmpty())
        val missingRate = formatter.external(externalModel(content = result, executedRate = null))
        assertNull(missingRate.details?.rate)
    }

    @Test
    fun `the mixed result retains both the on-chain prefix and the final provider stages`() {
        val parts = List(2) { mock(SwapPartModel::class.java) }
        val stages = listOf("Deposit", "Confirmation", "Payout").map { SwapStageModel(title = it, status = SwapStageStatus.COMPLETED) }
        val result = Content.Result(
            outcome = SwapExecutionOutcome.COMPLETED,
            date = "now",
            message = null,
            action = ExternalSwapExecutionModel.Action.ViewToken(label = "View DOT"),
            transaction = null,
            stages = stages,
        )

        val model = formatter.external(externalModel(content = result, parts = parts))

        assertSame(parts, model.parts)
        assertEquals(stages, model.stages)
    }

    @Test
    fun `provider support and retry preserve transaction and order references`() {
        val result = Content.Result(
            outcome = SwapExecutionOutcome.FAILED,
            date = "now",
            message = "Returned",
            action = ExternalSwapExecutionModel.Action.ContactSupport,
            transaction = "refund-hash",
        )
        val model = formatter.external(externalModel(result))

        assertTrue(model.primaryButton?.action is Action.ContactSupport)
        assertEquals("refund-hash", model.transaction)
        assertEquals("Returned", model.progress)
        assertTrue(model.errorBackground)
        assertEquals(R.color.text_negative, model.titleColor)
        assertTrue(model.canClose)
    }

    @Test
    fun `a returned deposit offers a new swap and retains its transaction`() {
        val result = Content.Result(
            outcome = SwapExecutionOutcome.REFUNDED,
            date = "now",
            message = "Returned",
            action = ExternalSwapExecutionModel.Action.Retry,
            transaction = "refund-hash",
        )
        val repeat = SwapHistoryRepeat(
            assetIn = FullChainAssetId(chainId = "intermediate", assetId = 0),
            assetOut = FullChainAssetId(chainId = "receive", assetId = 1),
            specifiedAmountPlanks = BigInteger.TEN,
        )
        val model = formatter.external(externalModel(content = result, repeat = repeat))

        assertEquals(Action.RetryOrder(params = repeat), model.primaryButton?.action)
        assertEquals(SwapExecutionOutcome.REFUNDED, model.header)
        assertFalse(model.errorBackground)
        assertEquals(R.color.text_primary, model.titleColor)
        assertEquals("refund-hash", model.transaction)
        assertNull(model.secondaryButton)
    }

    @Test
    fun `a provider result without proven spendable amount offers support instead of a prefilled retry`() {
        val result = Content.Result(
            outcome = SwapExecutionOutcome.EXPIRED,
            date = "now",
            message = "Unknown deposit",
            action = ExternalSwapExecutionModel.Action.Retry,
            transaction = "signed",
        )
        val model = formatter.external(externalModel(result))

        assertTrue(model.primaryButton?.action is Action.ContactSupport)
        assertEquals("signed", model.transaction)
    }

    @Test
    fun `a missing order clears stale operation details and exposes close`() {
        val model = formatter.missing()

        assertFalse(model.showOperationDetails)
        assertNull(model.details)
        assertNull(model.transaction)
        assertTrue(model.canClose)
        assertEquals(Action.Close, model.primaryButton?.action)
    }

    @Test
    fun `only an unpaid or pending order offers explicit confirmation`() {
        for (state in SwapExecutionProgress.Deposit.values()) {
            val model = formatter.deposit(state)
            when (state) {
                SwapExecutionProgress.Deposit.PREPARING -> {
                    assertNull(model.primaryButton)
                    assertFalse(model.canClose)
                    assertTrue(model.keepScreenOn)
                    assertSame(ExecutionTimerView.State.Indeterminate, model.timer)
                    assertEquals(R.string.swap_execution_preparing.toString(), model.progress)
                }
                SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION -> {
                    assertEquals(Action.Confirm, model.primaryButton?.action)
                    assertEquals(Action.Close, model.secondaryButton?.action)
                    assertTrue(model.showOperationDetails)
                }
                SwapExecutionProgress.Deposit.SIGNING -> {
                    assertNull(model.primaryButton)
                    assertFalse(model.canClose)
                    assertTrue(model.keepScreenOn)
                    assertEquals(R.string.swap_order_deposit_signing.toString(), model.progress)
                }
                SwapExecutionProgress.Deposit.BLOCKED -> {
                    assertEquals(Action.Close, model.primaryButton?.action)
                    assertNull(model.secondaryButton)
                    assertEquals(R.string.swap_order_deposit_blocked.toString(), model.subtitle)
                }
            }
        }
    }

    @Test
    fun `terminal startup errors use the existing messages without another send action`() {
        val errors = listOf(
            WatchOnlySwapOrderException() to R.string.account_watch_key_missing_description,
            SwapRegionUnavailableException() to R.string.swap_region_unavailable,
            DelayedSwapDepositException() to R.string.swap_order_deposit_requires_immediate_signing,
            IllegalStateException() to R.string.swap_order_submission_error,
        )
        for ((error, message) in errors) {
            val model = formatter.failed(SwapExecutionProgress.Result.Failed(error = error, stage = FailureStage.BEFORE_SUBMISSION))
            assertEquals(message.toString(), model.subtitle)
            assertEquals(Action.Close, model.primaryButton?.action)
            assertNull(model.secondaryButton)
        }
    }

    @Test
    fun `outside limits uses the final deposit asset for a mixed route`() = runTest {
        val chain = mock(Chain::class.java)
        val originalAsset = mock(Chain.Asset::class.java)
        val payAsset = mock(Chain.Asset::class.java)
        val receiveAsset = mock(Chain.Asset::class.java)
        whenever(originalAsset.symbol).thenReturn(TokenSymbol("HDX"))
        whenever(payAsset.symbol).thenReturn(TokenSymbol("DOT"))
        whenever(receiveAsset.symbol).thenReturn(TokenSymbol("TAO"))
        whenever(chain.assetsById).thenReturn(mapOf(0 to payAsset, 1 to receiveAsset, 2 to originalAsset))
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(mapOf("chain" to chain)))
        val operation = operationPayload(sourceAsset = AssetPayload(chainId = "chain", chainAssetId = 2))

        val model = formatter.outsideLimits(
            state = SwapExecutionProgress.OutsideLimits(payAmount = BigDecimal("10.000"), receiveAmount = BigDecimal("2.500")),
            operation = operation
        )

        verify(resourceManager).getString(R.string.swap_order_outside_limits, "10 DOT", "2.5 TAO")
        assertEquals(Action.Close, model.primaryButton?.action)
        assertNull(model.secondaryButton)
    }

    @Test
    fun `outside limits preserves amounts if an asset is unavailable`() = runTest {
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(emptyMap()))
        val operation = operationPayload()

        formatter.outsideLimits(
            state = SwapExecutionProgress.OutsideLimits(payAmount = BigDecimal("10.000"), receiveAmount = BigDecimal("2.500")),
            operation = operation
        )

        verify(resourceManager).getString(R.string.swap_order_outside_limits, "10", "2.5")
    }

    @Test
    fun `remaining route credit uses the token formatter output`() = runTest {
        val assetId = FullChainAssetId(chainId = "hub", assetId = 0)
        val asset = mock(Chain.Asset::class.java)
        val chain = mock(Chain::class.java)
        whenever(asset.precision).thenReturn(6.asPrecision())
        whenever(asset.symbol).thenReturn(TokenSymbol("DOT"))
        whenever(asset.chainId).thenReturn("hub")
        whenever(chain.assetsById).thenReturn(mapOf(0 to asset))
        whenever(chain.name).thenReturn("Asset Hub")
        whenever(chainRegistry.getChain("hub")).thenReturn(chain)
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(mapOf("hub" to chain)))
        tokenText = "1,234.50 DOT"
        val record = mock(SwapHistoryRecord::class.java)
        val id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap")
        whenever(record.id).thenReturn(id)
        val completed = mock(SwapCompletedOperationsModel::class.java)
        whenever(completedOperationsFormatter.format(record, mapOf("hub" to chain))).thenReturn(completed)
        whenever(assetsFormatter.format(record, mapOf("hub" to chain))).thenReturn(assets)
        val remaining = SwapExecutionProgress.Remaining(
            route = SwapRemainingRoute.Available(
                record = record,
                credit = ChainAssetIdWithAmount(chainAssetId = assetId, amount = BigInteger.valueOf(1_234_500_000)),
            ),
            reason = SwapExecutionProgress.Remaining.Reason.REVIEW,
        )

        val model = formatter.remaining(remaining)

        assertSame(assets, model.assets)
        assertEquals(Action.ReviewRemaining(id), model.primaryButton?.action)

        assertSame(completed, model.completedOperations)
        assertEquals(listOf("1234.5"), formattedAmounts.map { it.stripTrailingZeros().toPlainString() })
        verify(resourceManager).getString(R.string.swap_remaining_credit, "1,234.50 DOT", "Asset Hub")
    }

    private fun externalModel(
        content: Content,
        signedHash: String? = null,
        providerHash: String? = null,
        repeat: SwapHistoryRepeat? = null,
        trackingUnavailable: Boolean = false,
        parts: List<SwapPartModel> = emptyList(),
        executedRate: String? = "actual rate",
    ): ExternalSwapExecutionModel = ExternalSwapExecutionModel(
        exchangeId = "order-id",
        assets = assets,
        rate = "estimated rate",
        executedRate = executedRate,
        route = route,
        fee = FeeDisplay(title = "0.01 DOT", subtitle = null),
        recipient = recipient,
        executionTime = "5 min",
        content = content,
        depositTransaction = signedHash,
        providerDepositTransaction = providerHash,
        repeat = repeat,
        trackingUnavailable = trackingUnavailable,
        parts = parts,
    )

    private fun operationPayload(sourceAsset: AssetPayload = AssetPayload(chainId = "chain", chainAssetId = 0)): SwapOperationPayload {
        val quote = mock(SwapQuotePayload::class.java)
        val operation = mock(SwapOperationPayload::class.java)
        val depositAsset = AssetPayload(chainId = "chain", chainAssetId = 0)
        val receiveAsset = AssetPayload(chainId = "chain", chainAssetId = 1)
        val external = SwapRouteEdgePayload(
            assetIn = depositAsset,
            assetOut = receiveAsset,
            exchange = SwapRouteEdgePayload.Exchange.ExchangerA(payAssetId = 31, receiveAssetId = 47),
            pool = null,
            quotedAmount = BigInteger.TEN,
            quote = BigInteger.ONE,
        )
        val prefix = if (sourceAsset == depositAsset) {
            emptyList()
        } else {
            listOf(
                SwapRouteEdgePayload(
                    assetIn = sourceAsset,
                    assetOut = depositAsset,
                    exchange = SwapRouteEdgePayload.Exchange.OnChain(SwapExchangeType.HYDRATION),
                    pool = null,
                    quotedAmount = BigInteger.TEN,
                    quote = BigInteger.TEN,
                )
            )
        }
        whenever(quote.assetIn).thenReturn(sourceAsset)
        whenever(quote.assetOut).thenReturn(receiveAsset)
        whenever(quote.route).thenReturn(prefix + external)
        whenever(operation.quote).thenReturn(quote)
        return operation
    }
}
