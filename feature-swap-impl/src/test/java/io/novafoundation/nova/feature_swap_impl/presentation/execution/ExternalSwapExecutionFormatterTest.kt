package io.novafoundation.nova.feature_swap_impl.presentation.execution

import io.novafoundation.nova.common.data.network.AppLinksProvider
import io.novafoundation.nova.common.address.AddressIconGenerator
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.presentation.formatters.SwapRateFormatter
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapExecutionTimeRangePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeeAmountPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeeSegmentPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapQuotePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapRouteEdgePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapStartPayload
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution
import io.novafoundation.nova.feature_swap_impl.domain.history.createHistoryAsset
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.DepositState
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.Status
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.presentation.common.SwapExecutionTimeFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapPartsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapRecordAssetsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageStatus
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStagesFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.SwapFeeFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Content
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Stage
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionOutcome
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.ExternalSwapDetailsFormatter
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TokenRepository
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.model.AssetPayload
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.whenever
import java.math.BigDecimal
import java.math.BigInteger
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class ExternalSwapExecutionFormatterTest {

    private val resources = mock(ResourceManager::class.java) { call -> call.arguments.joinToString(" ") }

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val assetsFormatter = mock(SwapRecordAssetsFormatter::class.java)

    private val tokenRepository = mock(TokenRepository::class.java)

    private val tokenFormatter = mock(TokenFormatter::class.java) { call -> call.arguments.first().toString() }

    private val rateFormatter = mock(SwapRateFormatter::class.java)

    private val executionTimeFormatter = SwapExecutionTimeFormatter(resources)

    private val addressIconGenerator = mock(AddressIconGenerator::class.java)

    private val stagesFormatter = SwapStagesFormatter(resources)

    private val partsFormatter = SwapPartsFormatter(resourceManager = resources, tokenFormatter = tokenFormatter)

    private val appLinksProvider = mock(AppLinksProvider::class.java).apply {
        whenever(changeNowSupportUrl).thenReturn("https://support.test")
    }

    private val externalDetailsFormatter = ExternalSwapDetailsFormatter(
        addressIconGenerator = addressIconGenerator,
        appLinksProvider = appLinksProvider,
        tokenFormatter = tokenFormatter,
        resourceManager = resources,
        stagesFormatter = stagesFormatter,
    )

    private val feeFormatter = mock(SwapFeeFormatter::class.java) { "estimated fee" }

    private val recipientFormatter = mock(SwapExecutionRecipientFormatter::class.java)

    private val formatter = ExternalSwapExecutionFormatter(
        chainRegistry = chainRegistry,
        assetsFormatter = assetsFormatter,
        partsFormatter = partsFormatter,
        externalDetailsFormatter = externalDetailsFormatter,
        stagesFormatter = stagesFormatter,
        tokenRepository = tokenRepository,
        tokenFormatter = tokenFormatter,
        swapRateFormatter = rateFormatter,
        executionTimeFormatter = executionTimeFormatter,
        feeFormatter = feeFormatter,
        recipientFormatter = recipientFormatter,
        resourceManager = resources,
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
    fun `a mixed swap uses the actual starting spend for its live rate and keeps the completed transfer`() = runTest {
        val from = createHistoryAsset(id = FullChainAssetId(chainId = "hydra", assetId = 1), symbol = "DOT", precision = 1)
        val deposit = createHistoryAsset(id = execution.payAsset, symbol = "DOT", precision = 1)
        val to = createHistoryAsset(id = execution.receiveAsset, symbol = "TAO", precision = 1)
        val transfer = SwapHistoryStep.RouteEdge(exchangeType = SwapExchangeType.CROSS_CHAIN, assetIn = from, assetOut = deposit, poolId = null)
        val exchange = SwapHistoryStep.RouteEdge(exchangeType = SwapExchangeType.EXCHANGER_A, assetIn = deposit, assetOut = to, poolId = null)
        val receipt = SwapStepExecution(
            chainId = "hydra",
            createdAt = 1,
            signedHash = "transfer",
            blockHash = null,
            state = SwapStepExecution.State.Completed(BigInteger.valueOf(100)),
            actualSpentAmountInPlanks = BigInteger.valueOf(110),
        )
        val order = execution.copy(expectedReceiveAmount = BigDecimal("2.2"), depositState = DepositState.Submitted)
        val attempt = SwapHistoryStep.ExchangerA.OrderAttempt(
            attemptIndex = 0,
            key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("order")),
            state = ExternalSwapHistoryState.Created(order),
        )
        val record = SwapHistoryRecord(
            id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap"),
            amountIn = BigDecimal("12"),
            estimatedAmountOut = BigDecimal("2.3"),
            createdAt = null,
            steps = listOf(
                SwapHistoryStep.OnChain(route = listOf(transfer), execution = receipt),
                SwapHistoryStep.ExchangerA(route = listOf(exchange), attempts = listOf(attempt)),
            ),
            isTrackingUnavailable = true,
        )
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(emptyMap()))
        whenever(rateFormatter.format(BigDecimal("0.2"), requireNotNull(from.chainAsset), requireNotNull(to.chainAsset))).thenReturn("rate")

        val model = formatter.format(SwapExecutionProgress.Order(record = record), operation(), depositMillisRemaining = null, now = 0)

        assertEquals("rate", model.rate)
        assertNull(model.executedRate)
        assertEquals(listOf("hydra", "hub", "ChangeNOW", "bittensor"), model.route.stops.map { it.name })
        assertEquals(SwapStageStatus.COMPLETED, model.parts.first().header.status)
        assertEquals(listOf("hydra", "hub"), model.parts.first().route.stops.map { it.name })
        assertEquals(listOf("hub", "ChangeNOW", "bittensor"), model.parts.last().route.stops.map { it.name })
        assertEquals(listOf(0, 1), model.parts.map { it.breakdown.lastStep })
        assertEquals((model.content as Content.Running).stages, model.parts.last().stages)
        assertEquals(Action.ShowHistory(record.id), model.content.action)
        assertNull(model.repeat)
    }

    @Test
    fun `only known amounts on both sides produce an executed rate`() = runTest {
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(emptyMap()))
        val completed = terminalOrder(status = Status.COMPLETED, simulated = false)
        for (mixed in listOf(false, true)) {
            val record = record(completed, mixed)
            val input = requireNotNull(record.steps.first().assetIn.chainAsset)
            val output = requireNotNull(record.steps.last().assetOut.chainAsset)
            whenever(rateFormatter.format(BigDecimal("0.1"), input, output, isEstimate = false)).thenReturn("1 DOT = 0.1 TAO")
            whenever(rateFormatter.format(BigDecimal("0.1"), input, output, isEstimate = true)).thenReturn("1 DOT ≈ 0.1 TAO")

            val model = formatter.format(SwapExecutionProgress.Order(record = record), operation(), depositMillisRemaining = null, now = 0)

            assertEquals("1 DOT = 0.1 TAO", model.executedRate)
            assertEquals("1 DOT ≈ 0.1 TAO", model.rate)
        }
        val incomplete = record(completed.copy(actualReceiveAmount = null), mixed = false)
        val model = formatter.format(SwapExecutionProgress.Order(record = incomplete), operation(), depositMillisRemaining = null, now = 0)
        assertNull(model.executedRate)
    }

    @Test
    fun `confirming order displays its deposit alongside the active stage`() = runTest {
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(emptyMap()))
        val order = execution.copy(status = Status.CONFIRMING, signedHash = "deposit", depositTxHash = "deposit")
        val progress = SwapExecutionProgress.Order(record = record(order = order, mixed = true))

        val model = formatter.format(progress, operation(), depositMillisRemaining = null, now = 0)
        val provider = model.parts.last()
        assertEquals(SwapStageStatus.ACTIVE, provider.stages[1].status)
        assertEquals(execution.orderId, provider.rows.first().value)
        assertEquals("deposit", provider.rows.single { it.title == R.string.common_transaction_id }.value)
        assertTrue(provider.rows.none { it.title == R.string.swap_execution_provider_deposit_hash })
    }

    @Test
    fun `completed mixed swaps retain provider stages for real and simulated orders while direct swaps use the compact result`() = runTest {
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(emptyMap()))

        for (simulated in listOf(false, true)) {
            val order = terminalOrder(status = Status.COMPLETED, simulated = simulated)
            for (mixed in listOf(false, true)) {
                val progress = SwapExecutionProgress.Order(record = record(order = order, mixed = mixed))

                val model = formatter.format(progress = progress, operation = operation(), depositMillisRemaining = null, now = 0)
                val content = model.content as Content.Result

                assertEquals(if (mixed) List(3) { SwapStageStatus.COMPLETED } else emptyList(), content.stages.map { it.status })
                assertEquals(if (mixed) 2 else 1, model.parts.size)
                assertTrue(model.parts.last().stages.isEmpty())
                assertEquals(order.orderId, model.exchangeId)
                assertTrue(model.parts.last().rows.none { it.title == R.string.swap_external_exchange_id })
                assertEquals(SwapStageStatus.COMPLETED, model.parts.last().header.status)
                assertTrue(content.action is Action.ViewToken)
                assertNull(content.transaction)
            }
        }
    }

    @Test
    fun `mixed provider failure and refund keep their own terminal stage and action`() = runTest {
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(emptyMap()))

        for (simulated in listOf(false, true)) {
            for (status in listOf(Status.FAILED, Status.REFUNDED)) {
                val order = terminalOrder(status = status, simulated = simulated)
                val progress = SwapExecutionProgress.Order(record = record(order = order, mixed = true))

                val model = formatter.format(progress = progress, operation = operation(), depositMillisRemaining = null, now = 0)
                val content = model.content as Content.Result

                assertEquals(3, content.stages.size)
                assertEquals(SwapStageStatus.COMPLETED, content.stages.first().status)
                assertEquals(if (status == Status.REFUNDED) SwapStageStatus.REFUNDED else SwapStageStatus.FAILED, content.stages.last().status)
                assertEquals(
                    when {
                        status == Status.REFUNDED -> Action.Retry
                        simulated -> Action.Close
                        else -> Action.ContactSupport
                    },
                    content.action,
                )
                val refundHash = order.refundTxHash.takeIf { status == Status.REFUNDED && !simulated }
                assertEquals(refundHash, content.transaction)
                assertEquals(SwapStageStatus.COMPLETED, model.parts.first().header.status)
            }
        }
    }

    @Test
    fun `mixed deposit failures and expiry retain uncompleted provider stages`() = runTest {
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(emptyMap()))

        for (status in listOf(Status.EXPIRED, Status.DEPOSIT_FAILED, Status.DEPOSIT_BLOCKED)) {
            val order = execution.copy(status = status, signedHash = null, depositState = DepositState.Closed)
            val progress = SwapExecutionProgress.Order(record = record(order = order, mixed = true))

            val model = formatter.format(progress = progress, operation = operation(), depositMillisRemaining = null, now = 0)
            val content = model.content as Content.Result

            assertEquals(listOf(SwapStageStatus.FAILED, SwapStageStatus.UPCOMING, SwapStageStatus.UPCOMING), content.stages.map { it.status })
            assertEquals(1, model.parts.first().rows.size)
        }
    }

    @Test
    fun `only a continuation after a completed transfer explains the fee scope below the amount`() = runTest {
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(emptyMap()))
        val progress = SwapExecutionProgress.Order(record = record(order = execution, mixed = true))
        val start = SwapStartPayload.Continue(swapId = "swap", orderAttemptId = "order", firstStep = 1, order = SwapStartPayload.Order.New)

        assertNull(formatter.format(progress, operation(), depositMillisRemaining = null, now = 0).fee.subtitle)
        assertNull(formatter.format(progress, operation(start.copy(firstStep = 0)), depositMillisRemaining = null, now = 0).fee.subtitle)
        val resumedFee = formatter.format(progress, operation(start), depositMillisRemaining = null, now = 0).fee
        assertEquals("estimated fee", resumedFee.title)
        assertEquals(R.string.swap_execution_resumed_fees.toString(), resumedFee.subtitle)
    }

    @Test
    fun `an unknown status after deposit or lost tracking during a hold offers history`() = runTest {
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(emptyMap()))
        val order = execution.copy(status = Status.UNKNOWN, depositState = DepositState.ProviderConfirmed)
        val unknown = record(order = order, mixed = false)
        val hold = record(order = order.copy(status = Status.ON_HOLD), mixed = false).copy(isTrackingUnavailable = true)

        val running = formatter.format(SwapExecutionProgress.Order(unknown), operation(), depositMillisRemaining = null, now = 0).content as Content.Running
        val result = formatter.format(SwapExecutionProgress.Order(hold), operation(), depositMillisRemaining = null, now = 0).content as Content.Result

        assertTrue(running.canClose)
        assertEquals(Action.ShowHistory(unknown.id), running.action)
        assertEquals(Action.ContactSupport, result.action)
        assertEquals(Action.ShowHistory(hold.id), result.historyAction)
    }

    @Test
    fun `expiry after signing offers the same swap in history without declaring the deposit unpaid`() = runTest {
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(emptyMap()))
        val expired = execution.copy(status = Status.EXPIRED, depositState = DepositState.Closed)
        val record = record(order = expired, mixed = true)
        val model = formatter.format(SwapExecutionProgress.Order(record), operation(), depositMillisRemaining = null, now = 0)
        val result = model.content as Content.Result

        assertEquals(SwapExecutionOutcome.EXPIRED, result.outcome)
        assertEquals(Action.ShowHistory(record.id), result.action)
        assertEquals(R.string.swap_external_expired_unknown.toString(), result.message)
        assertNull(model.repeat)
    }

    @Test
    fun `expiry with a confirmed payment offers provider support and no retry`() = runTest {
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(emptyMap()))
        val expired = execution.copy(status = Status.EXPIRED, depositTxHash = "provider", depositState = DepositState.Closed)
        val progress = SwapExecutionProgress.Order(record = record(order = expired, mixed = false))
        val model = formatter.format(progress, operation(), depositMillisRemaining = null, now = 0)
        val result = model.content as Content.Result

        assertEquals(Action.ContactSupport, result.action)
        assertEquals(R.string.swap_external_failed_message.toString(), result.message)
        assertNull(model.repeat)
    }

    @Test
    fun `a rejected deposit with a hash does not claim that the transfer was never sent`() {
        val result = render(Status.DEPOSIT_FAILED) as Content.Result

        assertTrue(requireNotNull(result.message).startsWith(R.string.swap_external_deposit_rejected.toString()))
    }

    @Test
    fun `a direct exchange keeps its minute range next to a separate deposit countdown`() = runTest {
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(emptyMap()))
        val operation = operation()
        val terminal = mock(SwapRouteEdgePayload::class.java)
        val range = SwapExecutionTimeRangePayload(minMillis = 1.minutes.inWholeMilliseconds, maxMillis = 15.minutes.inWholeMilliseconds)
        whenever(terminal.exchangeType).thenReturn(SwapExchangeType.EXCHANGER_A)
        whenever(terminal.executionTime).thenReturn(range)
        whenever(operation.quote.route).thenReturn(listOf(terminal))
        whenever(operation.quote.executionMillis).thenReturn(emptyList())
        val order = execution.copy(depositState = DepositState.Submitted)
        val progress = SwapExecutionProgress.Order(record = record(order = order, mixed = false))

        val model = formatter.format(progress = progress, operation = operation, depositMillisRemaining = 6_000L, now = 0)

        assertEquals("${R.string.swap_execution_time_range_minutes} 1 15", model.executionTime)
        assertEquals(6.seconds, (model.content as Content.Running).countdown)

        whenever(terminal.executionTime).thenReturn(null)
        val withoutRange = formatter.format(progress = progress, operation = operation, depositMillisRemaining = 5_000L, now = 0)
        assertNull(withoutRange.executionTime)
        assertEquals(5.seconds, (withoutRange.content as Content.Running).countdown)
    }

    @Test
    fun `an elapsed countdown keeps waiting for provider confirmation`() {
        val order = execution.copy(depositState = DepositState.Submitted)
        val waiting = formatter.formatContent(order, "10 DOT", "TAO", null, null, 0L) as Content.Running

        assertTrue(waiting.message.contains("10 DOT"))
        assertNull(waiting.countdown)
        assertFalse(waiting.canClose)
        assertNull(waiting.action)
    }

    private fun terminalOrder(status: Status, simulated: Boolean): ExternalSwapExecution = execution.copy(
        orderId = if (simulated) "simulated0123456789abcd" else execution.orderId,
        status = status,
        actualPayAmount = BigDecimal.TEN,
        actualReceiveAmount = BigDecimal.ONE.takeIf { status == Status.COMPLETED },
        refundAmount = BigDecimal.TEN.takeIf { status == Status.REFUNDED },
        depositState = if (simulated) DepositState.Simulated else DepositState.ProviderConfirmed,
    )

    private fun record(order: ExternalSwapExecution, mixed: Boolean): SwapHistoryRecord {
        val deposit = createHistoryAsset(id = order.payAsset, symbol = "DOT", precision = 1)
        val receive = createHistoryAsset(id = order.receiveAsset, symbol = "TAO", precision = 1)
        val external = SwapHistoryStep.ExchangerA(
            route = listOf(
                SwapHistoryStep.RouteEdge(exchangeType = SwapExchangeType.EXCHANGER_A, assetIn = deposit, assetOut = receive, poolId = null)
            ),
            attempts = listOf(
                SwapHistoryStep.ExchangerA.OrderAttempt(
                    attemptIndex = 0,
                    key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("order")),
                    state = ExternalSwapHistoryState.Created(order),
                )
            ),
        )
        val steps = buildList {
            if (mixed) {
                val origin = createHistoryAsset(id = FullChainAssetId(chainId = "hydra", assetId = 1), symbol = "DOT", precision = 1)
                add(
                    SwapHistoryStep.OnChain(
                        route = listOf(
                            SwapHistoryStep.RouteEdge(exchangeType = SwapExchangeType.CROSS_CHAIN, assetIn = origin, assetOut = deposit, poolId = null)
                        ),
                        execution = SwapStepExecution(
                            chainId = origin.id.chainId,
                            createdAt = 1,
                            signedHash = "transfer",
                            blockHash = null,
                            state = SwapStepExecution.State.Completed(receivedAmountInPlanks = BigInteger.valueOf(100)),
                            actualSpentAmountInPlanks = BigInteger.valueOf(100),
                        ),
                    )
                )
            }
            add(external)
        }
        return SwapHistoryRecord(
            id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap"),
            amountIn = BigDecimal.TEN,
            estimatedAmountOut = BigDecimal.ONE,
            createdAt = null,
            steps = steps,
        )
    }

    private fun operation(start: SwapStartPayload = SwapStartPayload.New): SwapOperationPayload {
        val operation = mock(SwapOperationPayload::class.java)
        val quote = mock(SwapQuotePayload::class.java)
        val segment = mock(SwapFeeSegmentPayload::class.java)
        val fee = mock(SwapFeePayload::class.java)
        val amount = SwapFeeAmountPayload(asset = AssetPayload(chainId = "hub", chainAssetId = 0), amount = BigInteger.ONE)
        whenever(segment.submissionFee).thenReturn(amount)
        whenever(fee.segments).thenReturn(listOf(segment))
        whenever(quote.executionMillis).thenReturn(null)
        whenever(operation.start).thenReturn(start)
        whenever(operation.quote).thenReturn(quote)
        whenever(operation.fee).thenReturn(fee)
        return operation
    }

    @Test
    fun `the countdown ends after the deposit and the three stages retain their order`() {
        val stages = listOf(Status.AWAITING_DEPOSIT to Stage.DEPOSIT, Status.CONFIRMING to Stage.CONFIRMATION, Status.EXCHANGING to Stage.PAYOUT)
        stages.forEachIndexed { index, (status, stage) ->
            val running = render(status) as Content.Running
            assertEquals(stage, running.stage)
            assertEquals(3, running.stages.size)
            assertEquals(SwapStageStatus.ACTIVE, running.stages[index].status)
            assertEquals(2 - index, running.stages.count { it.status == SwapStageStatus.UPCOMING })
            assertEquals(index, running.stages.count { it.status == SwapStageStatus.COMPLETED })
            assertEquals(if (index == 0) 3.seconds else null, running.countdown)
        }
    }

    @Test
    fun `only refunded and failed deposit results offer the corresponding transaction`() {
        for ((status, hash) in listOf(Status.REFUNDED to "refund-hash", Status.EXPIRED to null, Status.DEPOSIT_FAILED to "deposit-hash")) {
            val result = if (status == Status.EXPIRED) {
                formatter.formatContent(execution.copy(status = status, signedHash = null), "10 DOT", "TAO", null, null, null) as Content.Result
            } else {
                render(status) as Content.Result
            }
            assertEquals(Action.Retry, result.action)
            assertEquals(hash, result.transaction)
        }
        val completed = render(Status.COMPLETED) as Content.Result
        assertTrue(completed.action is Action.ViewToken)
        assertNull(completed.transaction)
    }

    @Test
    fun `provider failure and hold offer support while an unknown status offers no retry`() {
        val result = render(Status.FAILED) as Content.Result
        assertEquals(Action.ContactSupport, result.action)
        assertNull(result.transaction)
        assertEquals(SwapExecutionOutcome.FAILED, result.outcome)

        val hold = render(Status.ON_HOLD) as Content.Result
        assertEquals(SwapExecutionOutcome.ON_HOLD, hold.outcome)
        assertEquals(Action.ContactSupport, hold.action)
        assertEquals(R.string.swap_external_hold_message.toString(), hold.message)
        val unknown = render(Status.UNKNOWN) as Content.Running
        assertEquals(Stage.UNKNOWN, unknown.stage)
        assertFalse(unknown.canClose)
    }

    @Test
    fun `a signed hash alone never unlocks normal close`() {
        val signed = render(Status.AWAITING_DEPOSIT) as Content.Running
        assertFalse(signed.canClose)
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
    fun `an acknowledged deposit unlocks close even before the provider advances its status`() {
        val waiting = execution.copy(depositState = DepositState.Submitted)
        val orders = listOf(waiting, waiting.copy(depositTxHash = "seen"), waiting.copy(actualPayAmount = BigDecimal.TEN))

        orders.forEach { order ->
            val content = formatter.formatContent(order, "10 DOT", "TAO", null, null, null) as Content.Running
            assertEquals(order != waiting, content.canClose)
            assertEquals(if (order == waiting) Stage.DEPOSIT else Stage.CONFIRMATION, content.stage)
        }
    }

    @Test
    fun `unknown provider status retains the known deposit fact`() {
        val content = formatter.formatContent(
            order = execution.copy(status = Status.UNKNOWN, depositState = DepositState.ProviderConfirmed),
            pay = "10 DOT",
            receiveSymbol = "TAO",
            refund = null,
            executionTime = null,
            depositMillis = null,
        ) as Content.Running

        assertEquals(1, content.stages.count { it.status == SwapStageStatus.COMPLETED })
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
