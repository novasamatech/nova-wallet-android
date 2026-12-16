package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.Status
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageStatus
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStagesFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Action
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class ExternalSwapDetailsFormatterTest {

    private val resourceManager = mock(ResourceManager::class.java) { call ->
        when (call.arguments.firstOrNull()) {
            R.string.swap_stage_exchange_id -> "Exchange ID ${call.arguments[1]}"
            R.string.swap_operations_summary -> "${call.arguments[1]} · ${call.arguments[2]}"
            else -> call.arguments.firstOrNull()?.toString()
        }
    }

    private val tokenFormatter = mock(TokenFormatter::class.java) { call -> call.arguments.first().toString() }

    private val stagesFormatter = SwapStagesFormatter(resourceManager = resourceManager)

    private val formatter = ExternalSwapDetailsFormatter(
        tokenFormatter = tokenFormatter,
        resourceManager = resourceManager,
        stagesFormatter = stagesFormatter,
    )

    private val execution = ExternalSwapExecution(
        orderId = "exchange-id",
        payAsset = FullChainAssetId(chainId = "hub", assetId = 0),
        receiveAsset = FullChainAssetId(chainId = "bittensor", assetId = 0),
        payAmount = BigDecimal.TEN,
        expectedReceiveAmount = BigDecimal.ONE,
        actualPayAmount = null,
        actualReceiveAmount = null,
        refundAmount = null,
        depositAddress = "deposit-address",
        payoutAddress = "recipient-address",
        refundAddress = "refund-address",
        signedHash = "signed-hash",
        depositTxHash = "provider-deposit-hash",
        payoutTxHash = "payout-hash",
        refundTxHash = "refund-hash",
        status = Status.AWAITING_DEPOSIT,
        depositState = ExternalSwapExecution.DepositState.Submitted,
        pollAfterSeconds = null,
        updatedAt = null,
    )

    @Test
    fun `simulated transactions stay copyable and simulated failures have no support link`() {
        val hub = mock(Chain::class.java)
        val bittensor = mock(Chain::class.java)
        val chains = mapOf("hub" to hub, "bittensor" to bittensor)
        val simulated = execution.copy(
            orderId = "simulated0123456789abcd",
            status = Status.FAILED,
            depositState = ExternalSwapExecution.DepositState.Simulated,
        )

        val model = formatter.format(simulated, chains)
        assertTrue(model.rows.all { it.action is Action.Copy })
        assertEquals(null, model.support)
        val completed = formatter.format(simulated.copy(status = Status.COMPLETED), chains)
        assertTrue(completed.rows.single { it.title == R.string.swap_history_payout_transaction }.action is Action.Copy)
    }

    @Test
    fun `pending has one deposit transaction and no repeated amounts or premature payout`() {
        val pending = execution.copy(status = Status.EXCHANGING, actualReceiveAmount = BigDecimal.TEN)
        val model = formatter.format(pending, emptyMap())

        assertEquals(
            listOf(R.string.swap_external_exchange_id, R.string.swap_history_deposit_address, R.string.common_transaction_id),
            model.rows.map { it.title },
        )
        assertEquals("depo...ress", model.rows[1].value.toString())
        assertEquals("deposit-address", (model.rows[1].action as Action.Copy).value)
        assertEquals("signed-hash", (model.rows[2].action as Action.Copy).value)
        assertEquals(null, model.support)
    }

    @Test
    fun `missing signed hash falls back to provider deposit without inventing a payout transaction`() {
        val completed = execution.copy(status = Status.COMPLETED, signedHash = null, payoutTxHash = null)
        val model = formatter.format(completed, emptyMap())

        assertEquals(3, model.rows.size)
        assertEquals("provider-deposit-hash", (model.rows.last().action as Action.Copy).value)
    }

    @Test
    fun `completed payout opens the receive network and refund opens the deposit network`() {
        val hub = mock(Chain::class.java)
        val bittensor = mock(Chain::class.java)
        val chains = mapOf("hub" to hub, "bittensor" to bittensor)
        val completed = formatter.format(execution.copy(status = Status.COMPLETED), chains)
        val refunded = formatter.format(execution.copy(status = Status.REFUNDED, refundAmount = BigDecimal.TEN), chains)

        assertEquals(
            listOf(
                R.string.swap_external_exchange_id,
                R.string.swap_history_deposit_address,
                R.string.common_transaction_id,
                R.string.swap_history_payout_transaction,
            ),
            completed.rows.map { it.title },
        )
        val transactions = completed.rows.mapNotNull { it.action as? Action.External }.filter { it.type is ExternalActions.Type.Extrinsic }
        assertEquals(listOf(hub, bittensor), transactions.map { it.chain })
        assertEquals(listOf("signed-hash", "payout-hash"), transactions.map { it.type.primaryValue })
        val refund = refunded.rows.single { it.title == R.string.swap_history_refund_transaction }.action as Action.External
        assertEquals(hub, refund.chain)
        assertEquals("refund-hash", refund.type.primaryValue)
    }

    @Test
    fun `provider failure and hold retain support and copyable exchange identity`() {
        listOf(Status.FAILED, Status.ON_HOLD).forEach { status ->
            val model = formatter.format(execution.copy(status = status), emptyMap())
            val exchangeId = model.rows.single { it.title == R.string.swap_external_exchange_id }.action as Action.Copy

            assertEquals("https://support.changenow.io/hc/en-us/requests/new", model.support?.url)
            assertEquals("exchange-id", exchangeId.value)
        }
    }

    @Test
    fun `provider evidence advances the displayed deposit stage before the status changes`() {
        val model = formatter.format(execution, emptyMap())

        assertEquals(listOf(SwapStageStatus.COMPLETED, SwapStageStatus.ACTIVE, SwapStageStatus.UPCOMING), model.stages.map { it.status })
        assertEquals(R.string.swap_external_confirmation_stage.toString(), model.stages[1].title)
    }

    @Test
    fun `signed hash alone keeps the deposit stage active`() {
        val unacknowledged = execution.copy(depositTxHash = null)

        val model = formatter.format(unacknowledged, emptyMap())

        assertEquals(listOf(SwapStageStatus.ACTIVE, SwapStageStatus.UPCOMING, SwapStageStatus.UPCOMING), model.stages.map { it.status })
    }

    @Test
    fun `history shows all stages completed only after provider completion`() {
        val pending = formatter.format(execution.copy(status = Status.EXCHANGING), emptyMap())
        val completed = formatter.format(execution.copy(status = Status.COMPLETED), emptyMap())

        assertEquals(listOf(SwapStageStatus.COMPLETED, SwapStageStatus.COMPLETED, SwapStageStatus.ACTIVE), pending.stages.map { it.status })
        assertEquals(List(3) { SwapStageStatus.COMPLETED }, completed.stages.map { it.status })
    }

    @Test
    fun `hold and provider failure retain an explicit stage and warning`() {
        val held = formatter.format(execution.copy(status = Status.ON_HOLD), emptyMap())
        val failed = formatter.format(execution.copy(status = Status.FAILED), emptyMap())

        assertEquals(SwapStageStatus.ON_HOLD, held.stages.last().status)
        assertEquals(R.string.swap_stage_verifying.toString(), held.stages.last().subtitle)
        assertEquals(R.string.swap_external_hold_message.toString(), held.warning)
        assertEquals(SwapStageStatus.FAILED, failed.stages.last().status)
        assertEquals("Exchange ID exchange-id", failed.stages.last().subtitle)
        assertEquals(R.string.swap_external_failed_message.toString(), failed.warning)
    }

    @Test
    fun `expired unpaid order does not mark the remaining stages complete`() {
        val expired = execution.copy(status = Status.EXPIRED, signedHash = null, depositTxHash = null)

        val model = formatter.format(expired, emptyMap())

        assertEquals(listOf(SwapStageStatus.FAILED, SwapStageStatus.UPCOMING, SwapStageStatus.UPCOMING), model.stages.map { it.status })
        assertEquals(R.string.swap_stage_expired.toString(), model.stages.first().subtitle)
        assertEquals(R.string.swap_external_expired_message.toString(), model.warning)
    }

    @Test
    fun `refund stage shows its input amount with a shortened refund address`() {
        val refunded = execution.copy(status = Status.REFUNDED, refundAmount = BigDecimal.TEN)

        val model = formatter.format(refunded, emptyMap())

        assertEquals(SwapStageStatus.REFUNDED, model.stages.last().status)
        assertEquals("10 · refu...ress", model.stages.last().subtitle)
        val refundAddress = model.rows.single { it.title == R.string.swap_history_refund_address }.action as Action.Copy
        assertEquals("refund-address", refundAddress.value)
    }

    @Test
    fun `expired signed deposit warns about an unknown outcome instead of claiming no payment`() {
        val expired = execution.copy(status = Status.EXPIRED, depositTxHash = null)

        val model = formatter.format(expired, emptyMap())

        assertEquals(R.string.swap_order_deposit_unknown.toString(), model.warning)
        assertEquals(null, model.stages.first().subtitle)
        val transaction = model.rows.single { it.title == R.string.common_transaction_id }.action as Action.Copy
        assertEquals("signed-hash", transaction.value)
    }

    @Test
    fun `unknown provider status keeps unobserved stages unknown with a deposit warning`() {
        val unknown = execution.copy(status = Status.UNKNOWN, depositTxHash = null)

        val model = formatter.format(unknown, emptyMap())

        assertEquals(listOf(SwapStageStatus.UNKNOWN, SwapStageStatus.UPCOMING, SwapStageStatus.UPCOMING), model.stages.map { it.status })
        assertEquals(R.string.swap_order_deposit_unknown.toString(), model.warning)
    }
}
