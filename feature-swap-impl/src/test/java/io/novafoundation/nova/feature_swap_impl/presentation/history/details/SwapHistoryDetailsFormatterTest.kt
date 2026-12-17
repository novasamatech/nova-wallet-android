package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution
import io.novafoundation.nova.feature_swap_impl.domain.history.createHistoryAsset
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_swap_impl.presentation.common.RealSwapRateFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapCompletedOperationsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapRecordAssetsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageStatus
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Action
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.AmountFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.FiatFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.whenever
import java.math.BigDecimal
import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class SwapHistoryDetailsFormatterTest {

    private val resourceManager = mock(ResourceManager::class.java) { call ->
        when (call.method.name) {
            "getString" -> when (call.arguments[0]) {
                R.string.swap_history_pair -> "${call.arguments[1]} → ${call.arguments[2]}"
                R.string.swap_history_estimated_amount -> "≈ ${call.arguments[1]}"
                R.string.swap_operations_on_network -> "On ${call.arguments[1]}"
                R.string.swap_operations_on_two_networks -> "On ${call.arguments[1]} and ${call.arguments[2]}"
                R.string.swap_operations_summary -> "${call.arguments[1]} · ${call.arguments[2]}"
                else -> call.arguments[0].toString()
            }
            "getQuantityString" -> if (call.arguments[1] == 1) "1 operation" else "${call.arguments[1]} operations"
            else -> null
        }
    }

    private val tokenFormatter = object : TokenFormatter {
        override fun formatToken(amount: BigDecimal, token: TokenSymbol, config: TokenConfig): CharSequence = "$amount ${token.value}"
    }

    private val fiatFormatter = mock(FiatFormatter::class.java)

    private val historyFormatter = SwapHistoryFormatter(
        tokenFormatter = tokenFormatter,
        fiatFormatter = fiatFormatter,
        resourceManager = resourceManager,
    )

    private val externalDetailsFormatter = mock(ExternalSwapDetailsFormatter::class.java)

    private val assetIconProvider = mock(AssetIconProvider::class.java)

    private val amountFormatter = mock(AmountFormatter::class.java)

    private val assetsFormatter = SwapRecordAssetsFormatter(
        assetIconProvider = assetIconProvider,
        amountFormatter = amountFormatter,
        tokenFormatter = tokenFormatter,
        resourceManager = resourceManager,
    )

    private val completedOperationsFormatter = SwapCompletedOperationsFormatter(
        resourceManager = resourceManager,
        tokenFormatter = tokenFormatter,
    )

    private val amountsFormatter = SwapHistoryAmountsFormatter(
        resourceManager = resourceManager,
        tokenFormatter = tokenFormatter,
        fiatFormatter = fiatFormatter,
        historyFormatter = historyFormatter,
        assetsFormatter = assetsFormatter,
    )

    private val swapRateFormatter = RealSwapRateFormatter()

    private val formatter = SwapHistoryDetailsFormatter(
        resourceManager = resourceManager,
        swapRateFormatter = swapRateFormatter,
        historyFormatter = historyFormatter,
        externalDetailsFormatter = externalDetailsFormatter,
        amountsFormatter = amountsFormatter,
        completedOperationsFormatter = completedOperationsFormatter,
    )

    private val assets = listOf("DOT", "HDX", "USDT").mapIndexed { index, symbol ->
        createHistoryAsset(id = FullChainAssetId(chainId = "chain", assetId = index), symbol = symbol, precision = 12)
    }

    private val chain = mock(Chain::class.java)

    private val chains = mapOf("chain" to chain)

    init {
        whenever(chain.id).thenReturn("chain")
        whenever(chain.name).thenReturn("Test")
        whenever(chain.assetsById).thenReturn(assets.associate { it.id.assetId to requireNotNull(it.chainAsset) })
    }

    @Test
    fun `simulated mixed history labels the test while retaining real prefix transaction actions`() {
        val first = SwapHistoryStep.OnChain(route = listOf(edge("DOT", "HDX")), execution = execution("real-prefix"))
        val external = SwapHistoryStep.ExchangerA(
            route = listOf(edge("HDX", "USDT")),
            attempts = emptyList(),
            simulation = ChangeNowSimulation.COMPLETED,
        )

        val model = format(record(first, external), chains)

        assertEquals(R.string.swap_simulation_status.toString(), model.status)
        assertTrue(requireNotNull(model.message).contains(R.string.swap_simulation_history_notice.toString()))
        val transaction = model.transactions.single { it.title == R.string.common_transaction_id }
        assertEquals("real-prefix", (transaction.action as Action.External).type.primaryValue)
    }

    @Test
    fun `batch renders one chain stop and one transaction`() {
        val batch = SwapHistoryStep.OnChain(route = listOf(edge("DOT", "HDX"), edge("HDX", "USDT")), execution = execution("hash"))

        val model = format(record(batch), chains)

        assertEquals(listOf("Test"), model.route.stops.map { it.name })
        assertEquals("hash", model.transactions.single { it.title == R.string.common_transaction_id }.value)
        assertEquals(null, model.completedOperations)
    }

    @Test
    fun `two transactions render in execution order without duplicating the route`() {
        val first = SwapHistoryStep.OnChain(route = listOf(edge("DOT", "HDX")), execution = execution("first"))
        val second = SwapHistoryStep.OnChain(route = listOf(edge("HDX", "USDT")), execution = execution("second"))

        val model = format(record(first, second), chains)
        assertEquals(listOf("first", "second"), model.transactions.map { it.value })
    }

    @Test
    fun `interrupted creation never displays the previous expired deposit as active`() {
        val execution = externalExecution(ExternalSwapExecution.Status.EXPIRED)
        val external = SwapHistoryStep.ExchangerA(
            route = listOf(edge("HDX", "USDT")),
            attempts = listOf(
                SwapHistoryStep.ExchangerA.OrderAttempt(
                    attemptIndex = 1,
                    key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("second")),
                    state = ExternalSwapHistoryState.CreationPending,
                ),
                SwapHistoryStep.ExchangerA.OrderAttempt(
                    attemptIndex = 0,
                    key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("first")),
                    state = ExternalSwapHistoryState.Created(execution),
                ),
            ),
        )

        val model = format(record(external), chains)

        assertTrue(model.transactions.isEmpty())
        assertEquals(R.string.swap_order_creation_unknown.toString(), model.message)
    }

    @Test
    fun `mixed refund uses external input currency and preserves original input summary`() {
        val externalExecution = externalExecution(ExternalSwapExecution.Status.REFUNDED)
        val externalDetails = ExternalSwapDetails(
            message = null,
            rows = emptyList(),
            support = null,
        )
        whenever(externalDetailsFormatter.format(externalExecution, chains)).thenReturn(externalDetails)
        val external = SwapHistoryStep.ExchangerA(
            route = listOf(edge("HDX", "USDT")),
            attempts = listOf(
                SwapHistoryStep.ExchangerA.OrderAttempt(
                    attemptIndex = 0,
                    key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("order")),
                    state = ExternalSwapHistoryState.Created(externalExecution),
                )
            ),
        )
        val first = SwapHistoryStep.OnChain(route = listOf(edge("DOT", "HDX")), execution = execution("prefix"))

        val model = format(record(first, external), chains)

        assertEquals(listOf(R.string.common_transaction_id), model.transactions.map { it.title })
        val cards = requireNotNull(model.assets)
        assertEquals("≈ 1 DOT", cards.assetIn.amount.token)
        assertEquals("≈ 10 USDT", cards.assetOut.amount.token)
        assertEquals("5 HDX", model.amount.token)
    }

    @Test
    fun `both restored and active swaps use the full pair and confirmed input without current fiat`() {
        val first = SwapHistoryStep.OnChain(
            route = listOf(edge("DOT", "HDX")),
            execution = execution("prefix").copy(actualSpentAmountInPlanks = BigInteger.TEN.pow(12)),
        )
        val final = SwapHistoryStep.ExchangerA(route = listOf(edge("HDX", "USDT")), attempts = emptyList())
        val original = record(first, final)
        val model = format(original, chains)
        val cards = requireNotNull(model.assets)

        assertEquals("1.000000000000 DOT", cards.assetIn.amount.token)
        assertEquals("≈ 10 USDT", cards.assetOut.amount.token)
        assertEquals(null, cards.assetIn.amount.fiat)
        assertEquals(null, cards.assetOut.amount.fiat)
        assertEquals(SwapHistoryDetailsModel.Button.Continue(original.id), model.button)
        assertEquals(null, format(original, emptyMap()).assets)
    }

    @Test
    fun `unknown payout stays unknown and a confirmed zero is shown as received`() {
        val missing = externalExecution(ExternalSwapExecution.Status.COMPLETED).copy(actualReceiveAmount = null)
        val zero = missing.copy(actualReceiveAmount = BigDecimal.ZERO)
        for (order in listOf(missing, zero)) {
            val attempt = SwapHistoryStep.ExchangerA.OrderAttempt(
                attemptIndex = 0,
                key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("order")),
                state = ExternalSwapHistoryState.Created(order),
            )
            val step = SwapHistoryStep.ExchangerA(route = listOf(edge("HDX", "USDT")), attempts = listOf(attempt))
            val details = ExternalSwapDetails(message = null, rows = emptyList(), support = null)
            whenever(externalDetailsFormatter.format(order, chains)).thenReturn(details)

            val model = format(record(step), chains)
            val expected = if (order == missing) "—" else "0 USDT"
            assertEquals(expected, requireNotNull(model.assets).assetOut.amount.token)
            assertEquals(expected, model.amount.token)
        }
    }

    @Test
    fun `XCM receipt block stays distinct from the signed extrinsic and its network`() {
        val transfer = SwapHistoryStep.OnChain(
            route = listOf(edge("DOT", "HDX")),
            execution = execution("origin-hash").copy(destinationChainId = "receiver", destinationBlockHash = "target-block"),
        )

        val model = format(record(transfer), chains)
        val target = model.transactions.single { it.title == R.string.swap_history_receiving_block }

        assertEquals("orig...hash", model.transactions.single { it.title == R.string.common_transaction_id }.value.toString())
        assertEquals("targ...lock", target.value.toString())
        assertEquals("receiver", target.secondary)
        assertEquals("target-block", (target.action as Action.Copy).value)
    }

    @Test
    fun `mixed batch exposes one completed operation with its confirmed receipt`() {
        val batch = SwapHistoryStep.OnChain(
            route = listOf(edge("DOT", "HDX"), edge("HDX", "USDT")),
            execution = execution("batch-hash").copy(state = SwapStepExecution.State.Completed(BigInteger.TWO * BigInteger.TEN.pow(12))),
        )
        val external = SwapHistoryStep.ExchangerA(route = listOf(edge("USDT", "DOT")), attempts = emptyList())

        val model = format(record(batch, external), chains)
        val completed = requireNotNull(model.completedOperations)

        assertEquals("On Test", completed.title)
        assertEquals(1, completed.operations.size)
        assertEquals(SwapStageStatus.COMPLETED, completed.operations.single().status)
        assertEquals("≈ 1 DOT → 2.000000000000 USDT · 1 operation", completed.summary)
        assertFalse(completed.summary.contains("10 DOT"))
    }

    @Test
    fun `completed prefix with no next transaction explains the stop without a running indicator`() {
        val first = SwapHistoryStep.OnChain(route = listOf(edge("DOT", "HDX")), execution = execution("completed"))
        val cancelled = execution("unused").copy(state = SwapStepExecution.State.NotSubmitted, signedHash = null)
        val external = SwapHistoryStep.ExchangerA(route = listOf(edge("USDT", "DOT")), attempts = emptyList())
        for (unsubmitted in listOf(null, cancelled)) {
            val next = SwapHistoryStep.OnChain(route = listOf(edge("HDX", "USDT")), execution = unsubmitted)
            val onChain = format(record(first, next), chains)
            assertEquals(SwapHistoryDetailsModel.Appearance.IDLE, onChain.appearance)
            assertEquals(R.string.swap_history_partially_completed.toString(), onChain.status)
            assertEquals(R.string.swap_history_unsubmitted_remainder.toString(), onChain.message)
            assertEquals(null, onChain.button)

            val mixed = format(record(first, next, external), chains)
            assertEquals(SwapHistoryDetailsModel.Appearance.IDLE, mixed.appearance)
            assertEquals(R.string.swap_remaining_review.toString(), mixed.message)
            assertTrue(mixed.button is SwapHistoryDetailsModel.Button.Continue)
            assertEquals(1, requireNotNull(mixed.completedOperations).operations.size)
        }
    }

    @Test
    fun `mixed history keeps unfinished operations outside the completed group`() {
        val completed = SwapHistoryStep.OnChain(route = listOf(edge("DOT", "HDX")), execution = execution("completed"))
        val pending = SwapHistoryStep.OnChain(
            route = listOf(edge("HDX", "USDT")),
            execution = execution("pending").copy(state = SwapStepExecution.State.AwaitingExecution),
        )
        val external = SwapHistoryStep.ExchangerA(route = listOf(edge("USDT", "DOT")), attempts = emptyList())

        val model = format(record(completed, pending, external), chains)

        assertEquals(SwapHistoryDetailsModel.Appearance.PENDING, model.appearance)
        assertEquals(1, requireNotNull(model.completedOperations).operations.size)
        assertEquals(2, model.transactions.count { it.title == R.string.common_transaction_id })
    }

    @Test
    fun `latest external stages and warning are forwarded alongside the complete route`() {
        val order = externalExecution(ExternalSwapExecution.Status.ON_HOLD)
        val stages = listOf(
            SwapStageModel(title = "Deposit", status = SwapStageStatus.COMPLETED),
            SwapStageModel(title = "Confirmation", status = SwapStageStatus.COMPLETED),
            SwapStageModel(title = "On hold", status = SwapStageStatus.ON_HOLD),
        )
        val details = ExternalSwapDetails(
            message = null,
            rows = emptyList(),
            support = null,
            stages = stages,
            warning = "Provider warning",
        )
        whenever(externalDetailsFormatter.format(order, chains)).thenReturn(details)
        val attempt = SwapHistoryStep.ExchangerA.OrderAttempt(
            attemptIndex = 0,
            key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("held-order")),
            state = ExternalSwapHistoryState.Created(order),
        )
        val external = SwapHistoryStep.ExchangerA(route = listOf(edge("HDX", "USDT")), attempts = listOf(attempt))

        val model = format(record(external), chains)

        assertEquals(stages, model.stages)
        assertEquals("Provider warning", model.warning)
        assertEquals(null, model.message)
    }

    @Test
    fun `unavailable tracking is shown as a warning without claiming a transaction outcome`() {
        val pending = SwapHistoryStep.OnChain(
            route = listOf(edge("DOT", "HDX")),
            execution = execution("unknown-hash").copy(state = SwapStepExecution.State.SubmissionUnknown),
        )

        val model = format(record(pending).copy(isTrackingUnavailable = true), chains)

        assertEquals(R.string.swap_tracking_unavailable.toString(), model.warning)
        assertEquals(null, model.message)
        assertEquals("unknown-hash", (model.transactions.single().action as Action.External).type.primaryValue)
        assertEquals(null, model.completedOperations)
    }

    @Test
    fun `pending and completed headers follow the output and only a settled rate is exact`() {
        val pending = externalExecution(ExternalSwapExecution.Status.CONFIRMING).copy(
            actualPayAmount = BigDecimal.TEN,
            expectedReceiveAmount = BigDecimal.ONE,
            refundAmount = null,
        )
        val completed = pending.copy(status = ExternalSwapExecution.Status.COMPLETED, actualReceiveAmount = BigDecimal("2"))
        fun details(order: ExternalSwapExecution): SwapHistoryDetailsModel {
            val attempt = SwapHistoryStep.ExchangerA.OrderAttempt(
                attemptIndex = 0,
                key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("exchange")),
                state = ExternalSwapHistoryState.Created(order),
            )
            val route = listOf(edge("HDX", "USDT").copy(exchangeType = SwapExchangeType.EXCHANGER_A))
            val step = SwapHistoryStep.ExchangerA(route = route, attempts = listOf(attempt))
            return format(record(step), chains)
        }

        val waiting = details(pending)
        val result = details(completed)
        assertEquals(SwapHistoryDetailsModel.Appearance.PENDING, waiting.appearance)
        assertEquals("≈ 1 USDT", waiting.amount.token)
        assertTrue(requireNotNull(waiting.rate).value.contains("≈"))
        assertEquals(null, waiting.button)
        assertEquals(SwapHistoryDetailsModel.Appearance.COMPLETED, result.appearance)
        assertEquals("2 USDT", result.amount.token)
        assertTrue(requireNotNull(result.rate).value.contains("="))
        assertEquals(R.string.swap_repeat_operation, result.button?.label)
    }

    private fun format(record: SwapHistoryRecord, chains: Map<String, Chain>): SwapHistoryDetailsModel {
        return formatter.format(record = record, chains = chains, accounts = emptyList(), prices = emptyMap())
    }

    private fun externalExecution(status: ExternalSwapExecution.Status) = ExternalSwapExecution(
        orderId = "external",
        payAsset = assets[1].id,
        receiveAsset = assets[2].id,
        payAmount = BigDecimal.TEN,
        expectedReceiveAmount = BigDecimal.ONE,
        actualPayAmount = null,
        actualReceiveAmount = null,
        refundAmount = BigDecimal("5"),
        depositAddress = "deposit",
        payoutAddress = "payout",
        refundAddress = "refund",
        signedHash = null,
        depositTxHash = null,
        payoutTxHash = null,
        refundTxHash = null,
        status = status,
        pollAfterSeconds = null,
        updatedAt = null,
        depositState = ExternalSwapExecution.DepositState.Closed,
    )

    private fun record(vararg steps: SwapHistoryStep) = SwapHistoryRecord(
        id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap"),
        amountIn = BigDecimal.ONE,
        estimatedAmountOut = BigDecimal.TEN,
        createdAt = null,
        steps = steps.toList(),
    )

    private fun edge(from: String, to: String) = SwapHistoryStep.RouteEdge(
        exchangeType = SwapExchangeType.HYDRATION,
        assetIn = assets.single { it.chainAsset?.symbol?.value == from },
        assetOut = assets.single { it.chainAsset?.symbol?.value == to },
        poolId = null,
    )

    private fun execution(hash: String) = SwapStepExecution(
        chainId = "chain",
        createdAt = 1,
        signedHash = hash,
        blockHash = null,
        state = SwapStepExecution.State.Completed(BigInteger.TEN),
    )
}
