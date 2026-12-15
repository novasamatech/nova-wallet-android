package io.novafoundation.nova.feature_swap_impl.presentation.execution

import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_swap_api.presentation.formatters.SwapRateFormatter
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.DepositState
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.Status
import io.novafoundation.nova.feature_swap_impl.presentation.common.SwapExecutionTimeFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Content
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Stage
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapProgressModel.StepStatus
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TokenRepository
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.AmountFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import kotlin.time.Duration.Companion.seconds

class ExternalSwapExecutionFormatterTest {

    private val resources = mock(ResourceManager::class.java) { call -> call.arguments.joinToString(" ") }
    private val formatter = ExternalSwapExecutionFormatter(
        mock(ChainRegistry::class.java),
        mock(AssetIconProvider::class.java),
        mock(TokenRepository::class.java),
        mock(AmountFormatter::class.java),
        mock(TokenFormatter::class.java),
        mock(SwapRateFormatter::class.java),
        SwapExecutionTimeFormatter(resources),
        resources,
    )

    private val execution = ExternalSwapExecution(
        orderId = "id", payAsset = FullChainAssetId("hub", 0), receiveAsset = FullChainAssetId("bittensor", 0),
        payAmount = BigDecimal.TEN, expectedReceiveAmount = BigDecimal.ONE, actualPayAmount = null,
        actualReceiveAmount = null, refundAmount = null, depositAddress = "deposit", payoutAddress = "recipient",
        refundAddress = "refund", signedHash = "deposit-hash", depositTxHash = null, payoutTxHash = "payout-hash",
        refundTxHash = "refund-hash", status = Status.AWAITING_DEPOSIT, pollAfterSeconds = null, updatedAt = null,
        depositState = DepositState.SubmissionUnknown,
    )

    @Test
    fun `the countdown ends after the deposit and the three stages retain their order`() {
        val stages = listOf(Status.AWAITING_DEPOSIT to Stage.DEPOSIT, Status.CONFIRMING to Stage.CONFIRMATION, Status.EXCHANGING to Stage.PAYOUT)
        stages.forEachIndexed { index, (status, stage) ->
            val running = render(status) as Content.Running
            assertEquals(stage, running.stage)
            assertEquals(3, running.steps.size)
            assertEquals(index, running.steps.count { it.status == StepStatus.COMPLETED })
            assertEquals(if (index == 0) 3.seconds else null, running.countdown)
        }
    }

    @Test
    fun `only refunded and failed deposit results offer the corresponding transaction`() {
        for ((status, hash) in listOf(Status.REFUNDED to "refund-hash", Status.EXPIRED to null, Status.DEPOSIT_FAILED to "deposit-hash")) {
            val result = render(status) as Content.Result
            assertEquals(Action.Retry, result.action)
            assertEquals(hash, result.transaction)
        }
        val completed = render(Status.COMPLETED) as Content.Result
        assertTrue(completed.action is Action.ViewToken)
        assertNull(completed.transaction)
    }

    @Test
    fun `provider failure shows support while hold and unknown remain in progress`() {
        val result = render(Status.FAILED) as Content.Result
        assertEquals(Action.ContactSupport, result.action)
        assertNull(result.transaction)
        assertEquals(R.string.common_failed.toString(), result.title)

        val hold = render(Status.ON_HOLD) as Content.Running
        assertEquals(Stage.ON_HOLD, hold.stage)
        assertEquals(Action.ContactSupport, hold.action)
        assertEquals(R.string.swap_history_on_hold.toString(), hold.progress)
        assertTrue(hold.canClose)
        assertEquals(Stage.UNKNOWN, (render(Status.UNKNOWN) as Content.Running).stage)
    }

    @Test
    fun `a persisted signed hash allows closing while its outcome is unknown`() {
        val signed = render(Status.AWAITING_DEPOSIT) as Content.Running
        assertTrue(signed.canClose)
        assertEquals(R.string.swap_order_deposit_unknown.toString(), signed.message)

        val unsigned = formatter.formatContent(
            order = execution.copy(signedHash = null, depositState = DepositState.Signing),
            pay = "10 DOT",
            receiveSymbol = "TAO",
            refund = null,
            executionTime = null,
            depositMillis = null,
        ) as Content.Running
        assertFalse(unsigned.canClose)
        assertEquals(R.string.swap_order_deposit_signing.toString(), unsigned.message)
    }

    @Test
    fun `unknown provider status retains the known deposit fact`() {
        val content = formatter.formatContent(
            order = execution.copy(status = Status.UNKNOWN, depositTxHash = "provider-hash"),
            pay = "10 DOT",
            receiveSymbol = "TAO",
            refund = null,
            executionTime = null,
            depositMillis = null,
        ) as Content.Running

        assertEquals(1, content.steps.count { it.status == StepStatus.COMPLETED })
        assertTrue(content.canClose)
    }

    @Test
    fun `a simulated order can close before any deposit and has no countdown`() {
        val simulated = execution.copy(
            orderId = "simulated0123456789abcd",
            signedHash = null,
            depositTxHash = null,
            depositState = DepositState.Simulated,
        )
        val content = formatter.formatContent(
            order = simulated,
            pay = "10 DOT",
            receiveSymbol = "TAO",
            refund = null,
            executionTime = null,
            depositMillis = 3_000L,
        ) as Content.Running

        assertTrue(content.canClose)
        assertNull(content.countdown)
        assertEquals(R.string.swap_simulation_waiting.toString(), content.message)
    }

    @Test
    fun `simulated failure and hold never offer real provider support`() {
        for (status in listOf(Status.FAILED, Status.DEPOSIT_BLOCKED, Status.ON_HOLD)) {
            val content = formatter.formatContent(
                order = execution.copy(orderId = "simulated0123456789abcd", status = status, depositState = DepositState.Simulated),
                pay = "10 DOT",
                receiveSymbol = "TAO",
                refund = null,
                executionTime = null,
                depositMillis = null,
            )
            when (content) {
                is Content.Result -> {
                    assertEquals(Action.Close, content.action)
                    assertNull(content.transaction)
                    assertTrue(requireNotNull(content.message).contains(R.string.swap_simulation_repeat_notice.toString()))
                }
                is Content.Running -> assertNull(content.action)
            }
        }
    }

    @Test
    fun `simulated refund does not open the synthetic refund transaction`() {
        val content = formatter.formatContent(
            order = execution.copy(orderId = "simulated0123456789abcd", status = Status.REFUNDED, depositState = DepositState.Simulated),
            pay = "10 DOT",
            receiveSymbol = "TAO",
            refund = "10 DOT",
            executionTime = null,
            depositMillis = null,
        ) as Content.Result

        assertEquals(Action.Retry, content.action)
        assertNull(content.transaction)
    }

    private fun render(status: Status) = formatter.formatContent(execution.copy(status = status), "10 DOT", "TAO", "10 DOT", "5–15 min", 3_000L)
}
