package io.novafoundation.nova.feature_swap_impl.presentation.execution

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.view.ExecutionTimerView
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapQuotePayload
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.swap.DelayedSwapDepositException
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress.Result.FailureStage
import io.novafoundation.nova.feature_swap_impl.domain.swap.WatchOnlySwapOrderException
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.SwapRouteModel
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Content
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Stage
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionProgressModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapProgressModel
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetsView
import io.novafoundation.nova.feature_wallet_api.presentation.model.AssetPayload
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.whenever
import java.math.BigDecimal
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

    private val resourceManager = mock(ResourceManager::class.java) { it.arguments.firstOrNull()?.toString() }

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val formatter = SwapExecutionProgressFormatter(
        resourceManager = resourceManager,
        chainRegistry = chainRegistry,
        externalFormatter = mock(ExternalSwapExecutionFormatter::class.java)
    )

    private val assets = mock(SwapAssetsView.Model::class.java)

    private val route = SwapRouteModel(stops = emptyList())

    @Test
    fun `preparing does not expose close or an unavailable order`() {
        val model = formatter.preparing()

        assertTrue(model.shimmer)
        assertTrue(model.keepScreenOn)
        assertFalse(model.canClose)
        assertNull(model.primaryButton)
        assertEquals(R.string.swap_execution_preparing.toString(), model.progress)
        assertFalse(model.showOperationDetails)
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
            val running = Content.Running(stage = stage, progress = "1 of 3", message = "Sending", countdown = 3.seconds, steps = emptyList())
            val model = formatter.external(externalModel(running))

            assertEquals(stage != Stage.DEPOSIT, model.canClose)
            assertEquals(stage == Stage.DEPOSIT, model.keepScreenOn)
            assertEquals(if (stage == Stage.DEPOSIT) null else Action.Close, model.primaryButton?.action)
            assertSame(assets, model.details?.assets)
            assertEquals("recipient", model.details?.recipient)
            assertNull(model.details?.exchangeId)
        }
    }

    @Test
    fun `completed provider result displays actual amounts and a token action with done`() {
        val result = Content.Result(
            title = "Completed",
            date = "now",
            message = null,
            action = ExternalSwapExecutionModel.Action.ViewToken(label = "View TAO"),
            transaction = null,
        )
        val model = formatter.external(externalModel(result))

        assertSame(assets, model.details?.assets)
        assertEquals("actual rate", model.details?.rate)
        assertEquals("estimated rate", model.details?.estimatedRate)
        assertEquals(Action.ViewToken, model.primaryButton?.action)
        assertEquals(Action.Close, model.secondaryButton?.action)
        assertEquals("order", model.details?.exchangeId)
        assertNull(model.details?.recipient)
        assertNull(model.details?.executionTime)
        assertSame(ExecutionTimerView.State.Success, model.timer)
    }

    @Test
    fun `provider support and retry preserve transaction and order references`() {
        val result = Content.Result(
            title = "Failed",
            date = "now",
            message = "Returned",
            action = ExternalSwapExecutionModel.Action.ContactSupport,
            transaction = "refund-hash",
        )
        val model = formatter.external(externalModel(result))

        assertTrue(model.primaryButton?.action is Action.ContactSupport)
        assertEquals("order", model.supportId)
        assertEquals("refund-hash", model.transaction)
        assertEquals("Returned", model.message)
        assertTrue(model.canClose)
    }

    @Test
    fun `a returned deposit offers a new swap and retains its transaction`() {
        val result = Content.Result(
            title = "Refunded",
            date = "now",
            message = "Returned",
            action = ExternalSwapExecutionModel.Action.Retry,
            transaction = "refund-hash",
        )
        val model = formatter.external(externalModel(result))

        assertEquals(Action.Retry, model.primaryButton?.action)
        assertEquals("refund-hash", model.transaction)
        assertNull(model.supportId)
        assertNull(model.secondaryButton)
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
                SwapExecutionProgress.Deposit.CREATION_PENDING, SwapExecutionProgress.Deposit.AWAITING_CONFIRMATION -> {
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
    fun `outside limits uses provider amounts and the corresponding asset symbols`() = runTest {
        val chain = mock(Chain::class.java)
        val payAsset = mock(Chain.Asset::class.java)
        val receiveAsset = mock(Chain.Asset::class.java)
        whenever(payAsset.symbol).thenReturn(TokenSymbol("DOT"))
        whenever(receiveAsset.symbol).thenReturn(TokenSymbol("TAO"))
        whenever(chain.assetsById).thenReturn(mapOf(0 to payAsset, 1 to receiveAsset))
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(mapOf("chain" to chain)))
        val operation = operationPayload()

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

    private fun externalModel(content: Content): ExternalSwapExecutionModel = ExternalSwapExecutionModel(
        assets = assets,
        rate = "estimated rate",
        executedRate = "actual rate",
        route = route,
        fee = "0.01 DOT",
        recipient = "recipient",
        executionTime = "5 min",
        exchangeId = "order",
        content = content,
    )

    private fun operationPayload(): SwapOperationPayload {
        val quote = mock(SwapQuotePayload::class.java)
        val operation = mock(SwapOperationPayload::class.java)
        whenever(quote.assetIn).thenReturn(AssetPayload(chainId = "chain", chainAssetId = 0))
        whenever(quote.assetOut).thenReturn(AssetPayload(chainId = "chain", chainAssetId = 1))
        whenever(operation.quote).thenReturn(quote)
        return operation
    }
}
