package io.novafoundation.nova.feature_swap_impl.data.repository

import com.google.gson.Gson
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.common.data.storage.Preferences
import io.novafoundation.nova.core_db.converters.SwapConverters
import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.core_db.model.SwapExchangeTypeLocal
import io.novafoundation.nova.core_db.model.SwapExchangerAOrderLinkLocal
import io.novafoundation.nova.core_db.model.SwapFeeLocal
import io.novafoundation.nova.core_db.model.SwapLocal
import io.novafoundation.nova.core_db.model.SwapRouteEdgeLocal
import io.novafoundation.nova.core_db.model.SwapStepExecutionLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.core_db.model.SwapStepStatusJoin
import io.novafoundation.nova.core_db.model.SwapWithDetails
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationFeeDisplayData.SwapFeeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.fee.SubmissionOnlyAtomicSwapOperationFee
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.data.SwapSource
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderRepository
import io.novafoundation.nova.feature_swap_impl.data.fees.SwapPaidFeeSource
import io.novafoundation.nova.feature_swap_impl.data.mapSwapStepsToCreateParams
import io.novafoundation.nova.feature_swap_impl.data.mapSwapStepsToLocal
import io.novafoundation.nova.feature_swap_impl.domain.history.CreateSwapHistoryEntryParams
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapContinuation
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.createHistoryAsset
import io.novafoundation.nova.feature_swap_impl.domain.history.historyFees
import io.novafoundation.nova.feature_swap_impl.domain.history.repeatParams
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.test_shared.whenever
import java.math.BigDecimal
import java.math.BigInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

@OptIn(ExperimentalCoroutinesApi::class)
class SwapHistoryRepositoryTest {

    private val swapSource = mock(SwapSource::class.java)

    private val orderRepository = mock(ExchangerAOrderRepository::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val chains = MutableStateFlow<Map<ChainId, Chain>>(emptyMap())

    private val paidFeeSource = mock(SwapPaidFeeSource::class.java)

    private val preferences = mock(Preferences::class.java)

    private val repository = SwapHistoryRepository(
        swapSource = swapSource,
        orderRepository = orderRepository,
        chainRegistry = chainRegistry,
        paidFeeSource = paidFeeSource,
        preferences = preferences,
    )

    init {
        whenever(chainRegistry.chainsById).thenReturn(chains)
    }

    @Test
    fun `activity reads only the selected wallet status projection and suppresses repeated values`() = runTest {
        val projection = SwapStepStatusJoin(
            swapId = "swap", position = 0, type = SwapStepLocal.Type.ON_CHAIN,
            executionState = SwapStepExecutionLocal.State.SIGNING, orderAttemptId = null,
            createdOrderId = null, blockReason = null, submissionState = null, providerState = null, depositClosed = null,
        )
        val key = "swap.history.viewed.active.7"
        val changes = MutableStateFlow(key)
        whenever(preferences.keyFlow(key)).thenReturn(changes)
        whenever(preferences.getStringSet(key)).thenReturn(emptySet())
        val statuses = MutableStateFlow(listOf(projection))
        whenever(swapSource.observeStepStatuses(7)).thenReturn(statuses)
        val values = mutableListOf<Boolean>()
        val collection = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.observeHasActiveSwap(7).collect { values.add(it) }
        }

        statuses.value = listOf(projection.copy(executionState = SwapStepExecutionLocal.State.AWAITING_EXECUTION))
        runCurrent()
        repository.markHistoryViewed(metaAccountId = 7, active = setOf("swap"), resumable = emptySet())
        verify(preferences).putStringSet(key, setOf("swap"))
        whenever(preferences.getStringSet(key)).thenReturn(setOf("swap"))
        changes.value = "updated"
        runCurrent()
        assertEquals(listOf(true, false), values)
        statuses.value = listOf(projection, projection.copy(swapId = "new"))
        runCurrent()
        statuses.value = listOf(projection.copy(executionState = SwapStepExecutionLocal.State.COMPLETED))
        statuses.value = emptyList()
        runCurrent()

        assertEquals(listOf(true, false, true, false), values)
        verify(swapSource).observeStepStatuses(7)
        verifyNoInteractions(orderRepository, chainRegistry)
        collection.cancel()
    }

    @Test
    fun `empty history emits an empty snapshot`() = runTest {
        whenever(swapSource.observeHistory(7)).thenReturn(flowOf(emptyList()))

        val snapshot = repository.observeHistory(7).first()

        assertEquals(emptyList<SwapHistoryRecord>(), snapshot.records)
        assertEquals(emptySet<OrderAttemptKey>(), snapshot.orderKeys)
    }

    @Test
    fun `history includes an on-chain swap before any transaction or order exists`() = runTest {
        whenever(swapSource.observeHistory(7)).thenReturn(flowOf(listOf(savedSwap())))

        val snapshot = repository.observeHistory(7).first()

        assertEquals(SwapHistoryItemId(7, "swap"), snapshot.records.single().id)
        assertEquals(SwapHistoryRecord.Status.NOT_STARTED, snapshot.records.single().status)
        assertNull(snapshot.records.single().steps.single().estimatedAmountInPlanks)
        assertNull(snapshot.records.single().steps.single().estimatedAmountOutPlanks)
        assertTrue(snapshot.records.single().steps.single().networkFees.isEmpty())
        assertEquals(emptySet<OrderAttemptKey>(), snapshot.orderKeys)
    }

    @Test
    fun `removed simulation scenarios stay readable and cannot continue as live swaps`() = runTest {
        val link = SwapExchangerAOrderLinkLocal(metaId = 7, orderAttemptId = "original", swapId = "swap", stepId = "0")
        val original = savedSwap(listOf(link))
        val json = """[{"exchangeType":"EXCHANGER_A","assetIn":{"chainId":"pay","assetId":0},
            "assetOut":{"chainId":"pay","assetId":1},"simulationScenario":"REMOVED_SCENARIO"}]"""
        val gson = Gson()
        val swapConverters = SwapConverters(gson)
        val step = original.steps.single().copy(route = swapConverters.toRoute(json))
        val saved = SwapWithDetails(swap = original.swap, steps = listOf(step), orderLinks = original.orderLinks)
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString(link.orderAttemptId))
        whenever(orderRepository.observeHistoryState(key)).thenReturn(flowOf(ExternalSwapHistoryState.CreationPending))
        whenever(swapSource.observeHistory(7)).thenReturn(flowOf(listOf(saved)))

        val record = repository.observeHistory(7).first().records.single()

        assertEquals(ChangeNowSimulation.UNSUPPORTED, record.simulation)
        assertEquals(SwapContinuation.Unavailable, record.continuation)
        assertEquals(ChangeNowSimulation.UNSUPPORTED, mapSwapStepsToCreateParams(saved.steps).single().simulation)
    }

    @Test
    fun `creation pending remains active without polling a missing provider ID`() = runTest {
        val links = listOf("first", "second").map { SwapExchangerAOrderLinkLocal(7, it, "swap", "0") }
        val saved = savedSwap(links)
        whenever(swapSource.observeHistory(7)).thenReturn(flowOf(listOf(saved)))
        val keys = links.map { OrderAttemptKey(7, OrderAttemptId.fromString(it.orderAttemptId)) }
        keys.forEach { whenever(orderRepository.observeHistoryState(it)).thenReturn(flowOf(ExternalSwapHistoryState.CreationPending)) }

        val snapshot = repository.observeHistory(7).first()

        assertEquals(SwapHistoryItemId(7, "swap"), snapshot.records.single().id)
        assertEquals(emptySet<OrderAttemptKey>(), snapshot.orderKeys)
        assertEquals(SwapHistoryRecord.Status.UNKNOWN, snapshot.records.single().status)
        assertEquals(true, snapshot.records.single().isActive)
    }

    @Test
    fun `details use the requested wallet and include swaps without external orders`() = runTest {
        whenever(swapSource.observeSwap(7, "swap")).thenReturn(flowOf(savedSwap()))
        whenever(swapSource.observeSwap(8, "swap")).thenReturn(flowOf(null))

        whenever(swapSource.observeHistory(7)).thenReturn(flowOf(listOf(savedSwap())))
        val record = repository.observeDetails(7, "swap").first()

        assertEquals("swap", record?.id?.swapId)
        assertEquals(record, repository.observeHistory(7).first().records.single())
        assertNull(repository.observeDetails(8, "swap").first())
        verify(swapSource).observeSwap(7, "swap")
        verify(swapSource).observeSwap(8, "swap")
    }

    @Test
    fun `history and reopened details retain the last confirmed amount and side for repeating`() = runTest {
        val original = savedSwap()
        val assetIn = createHistoryAsset(id = FullChainAssetId(chainId = "pay", assetId = 0), symbol = "IN", precision = 6)
        val assetOut = createHistoryAsset(id = FullChainAssetId(chainId = "pay", assetId = 1), symbol = "OUT", precision = 12)
        val chain = mock(Chain::class.java)
        whenever(chain.assetsById).thenReturn(mapOf(0 to requireNotNull(assetIn.chainAsset), 1 to requireNotNull(assetOut.chainAsset)))
        chains.value = mapOf("pay" to chain)
        val completed = original.steps.single().copy(execution = savedExecution("complete"))
        val records = MutableStateFlow<SwapWithDetails?>(null)
        whenever(swapSource.observeSwap(7, "swap")).thenReturn(records)
        for (specifiedIn in listOf(true, false)) {
            for (confirmedAmount in listOf("10", "8")) {
                val terms = original.swap.copy(requestedAmount = confirmedAmount, specifiedIn = specifiedIn)
                val saved = SwapWithDetails(swap = terms, steps = listOf(completed), orderLinks = emptyList())
                records.value = saved
                whenever(swapSource.observeHistory(7)).thenReturn(flowOf(listOf(saved)))

                val details = requireNotNull(repository.observeDetails(7, "swap").first())
                assertEquals(details, repository.observeHistory(7).first().records.single())
                assertEquals(BigDecimal(confirmedAmount), details.requestedAmount)
                assertEquals(if (specifiedIn) SwapDirection.SPECIFIED_IN else SwapDirection.SPECIFIED_OUT, details.direction)
                val repeat = requireNotNull(details.repeatParams())
                val precision = if (specifiedIn) 6 else 12
                assertEquals(BigDecimal(confirmedAmount).movePointRight(precision).toBigInteger(), repeat.specifiedAmountPlanks)
                assertEquals(details.direction, repeat.direction)
            }
        }
    }

    @Test
    fun `batch route is one persisted step with one execution and terminal orders`() = runTest {
        val original = savedSwap()
        val first = original.steps.single().copy(route = listOf(edge(0), edge(1)), execution = savedExecution("batch"))
        val external = SwapStepLocal(
            swapId = "swap",
            id = "2",
            position = 1,
            type = SwapStepLocal.Type.EXCHANGER_A,
            route = listOf(edge(2).copy(exchangeType = SwapExchangeTypeLocal.EXCHANGER_A)),
        )
        val links = listOf(
            SwapExchangerAOrderLinkLocal(metaId = 7, orderAttemptId = "new", swapId = "swap", stepId = "2", attemptIndex = 1),
            SwapExchangerAOrderLinkLocal(metaId = 7, orderAttemptId = "old", swapId = "swap", stepId = "2", attemptIndex = 0),
        )
        val saved = SwapWithDetails(swap = original.swap, steps = listOf(external, first), orderLinks = links)
        val execution = mock(ExternalSwapExecution::class.java)
        val oldKey = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("old"))
        val newKey = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("new"))
        whenever(swapSource.observeHistory(7)).thenReturn(flowOf(listOf(saved)))
        whenever(orderRepository.observeHistoryState(oldKey)).thenReturn(flowOf(ExternalSwapHistoryState.Created(execution)))
        whenever(orderRepository.observeHistoryState(newKey)).thenReturn(flowOf(ExternalSwapHistoryState.CreationPending))

        val snapshot = repository.observeHistory(7).first()
        val record = snapshot.records.single()
        val batch = record.steps[0] as SwapHistoryStep.OnChain
        val orderStep = record.steps[1] as SwapHistoryStep.ExchangerA

        assertEquals(2, record.steps.size)
        assertEquals(listOf(0, 1), batch.route.map { it.assetIn.id.assetId })
        assertEquals("hash-batch", batch.execution?.signedHash)
        assertEquals(1, orderStep.route.size)
        assertEquals(listOf(oldKey, newKey), orderStep.attempts.map { it.key })
        assertEquals(ExternalSwapHistoryState.CreationPending, orderStep.latestAttempt?.state)
        assertEquals(SwapHistoryRecord.Status.UNKNOWN, record.status)
        assertEquals(setOf(oldKey), snapshot.orderKeys)
    }

    @Test
    fun `separate transactions stay separate steps and preparation still reads stored edges`() = runTest {
        val original = savedSwap()
        val first = original.steps.single().copy(execution = savedExecution("first"))
        val second = first.copy(id = "1", position = 1, route = listOf(edge(1)), execution = savedExecution("second"))
        val saved = SwapWithDetails(swap = original.swap, steps = listOf(second, first), orderLinks = emptyList())
        whenever(swapSource.observeSwap(7, "swap")).thenReturn(flowOf(saved))
        whenever(swapSource.findSwap("swap")).thenReturn(saved)

        val record = requireNotNull(repository.observeDetails(7, "swap").first())
        val steps = record.steps.map { it as SwapHistoryStep.OnChain }
        assertEquals(listOf(1, 1), steps.map { it.route.size })
        assertEquals(listOf("hash-first", "hash-second"), steps.map { it.execution?.signedHash })
        assertEquals(listOf("0", "1"), repository.steps(7, "swap").map { it.id })
        assertEquals(listOf(0, 1), repository.steps(7, "swap").map { it.segmentIndex })
    }

    @Test
    fun `preparation round trips batch and external route without flattening stored steps`() {
        val steps = (0..2).map { index ->
            CreateSwapHistoryEntryParams.Step(
                id = index.toString(),
                exchangeType = if (index == 2) SwapExchangeType.EXCHANGER_A else SwapExchangeType.HYDRATION,
                assetIn = FullChainAssetId(chainId = "chain", assetId = index),
                assetOut = FullChainAssetId(chainId = "chain", assetId = index + 1),
                poolId = "pool-$index",
                segmentIndex = if (index == 2) 1 else 0,
                simulation = if (index == 2) ChangeNowSimulation.ON_HOLD else ChangeNowSimulation.DISABLED,
                position = index,
                estimatedAmountInPlanks = BigInteger.valueOf(1000).takeIf { index != 1 },
                estimatedAmountOutPlanks = BigInteger.valueOf(2000).takeIf { index != 0 },
            )
        }
        val params = CreateSwapHistoryEntryParams(
            id = "swap", metaAccountId = 7, amountIn = BigDecimal.ONE, estimatedAmountOut = BigDecimal.TEN,
            requestedAmount = BigDecimal.ONE, direction = SwapDirection.SPECIFIED_IN, slippage = 0.01, confirmedAt = 1,
            steps = steps, fees = emptyList(),
        )

        val stored = mapSwapStepsToLocal(params)

        assertEquals(listOf("0", "2"), stored.map { it.id })
        assertEquals(listOf(0, 1), stored.map { it.position })
        assertEquals(listOf(SwapStepLocal.Type.ON_CHAIN, SwapStepLocal.Type.EXCHANGER_A), stored.map { it.type })
        assertTrue(stored.first().route.all { it.simulationScenario == null })
        assertEquals(ChangeNowSimulation.ON_HOLD, stored.last().route.single().simulationScenario)
        assertEquals(steps, mapSwapStepsToCreateParams(stored.reversed()))
    }

    @Test
    fun `a batch and an external step retain separate planned net amounts and network fees`() = runTest {
        val original = savedSwap()
        val batch = original.steps.single().copy(
            route = listOf(
                edge(0).copy(estimatedAmountInPlanks = "1000"),
                edge(1).copy(estimatedAmountOutPlanks = "2000"),
            ),
        )
        val external = SwapStepLocal(
            swapId = "swap",
            id = "2",
            position = 1,
            type = SwapStepLocal.Type.EXCHANGER_A,
            route = listOf(
                edge(2).copy(
                    exchangeType = SwapExchangeTypeLocal.EXCHANGER_A,
                    estimatedAmountInPlanks = "2000",
                    estimatedAmountOutPlanks = "3000",
                )
            ),
        )
        val confirmedFees = listOf(
            routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.SUBMISSION, amount = "2"),
            routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.PAID_BY_ACCOUNT, amount = "3"),
            routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.PAID_FROM_AMOUNT, amount = "4"),
            routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.SERVICE_COMMISSION, amount = "99"),
            routeFee(segmentIndex = 1, kind = SwapFeeLocal.Kind.SUBMISSION, amount = "5"),
        )
        val swap = original.swap.copy(confirmedFees = confirmedFees)
        val saved = MutableStateFlow(SwapWithDetails(swap = swap, steps = listOf(batch, external), orderLinks = emptyList()))
        whenever(swapSource.observeSwap(7, "swap")).thenReturn(saved)
        val pending = requireNotNull(repository.observeDetails(7, "swap").first())

        assertEquals(BigInteger.valueOf(1000), pending.steps.first().estimatedAmountInPlanks)
        assertEquals(BigInteger.valueOf(2000), pending.steps.first().estimatedAmountOutPlanks)
        assertEquals(
            listOf(historyFee(type = SwapFeeType.NETWORK, amount = 2), historyFee(type = SwapFeeType.CROSS_CHAIN, amount = 7)),
            pending.steps.first().networkFees,
        )
        assertEquals(BigInteger.valueOf(2000), pending.steps.last().estimatedAmountInPlanks)
        assertEquals(BigInteger.valueOf(3000), pending.steps.last().estimatedAmountOutPlanks)
        assertEquals(listOf(historyFee(type = SwapFeeType.NETWORK, amount = 5)), pending.steps.last().networkFees)
        assertEquals(BigInteger.valueOf(2), pending.submissionFees[0]?.amount)
        assertEquals(BigInteger.valueOf(5), pending.submissionFees[1]?.amount)
    }

    @Test
    fun `signing and cancellation never replace net route estimates with gross limits`() = runTest {
        val original = savedSwap()
        val swap = original.swap
        val batch = original.steps.single().copy(
            route = listOf(edge(0).copy(estimatedAmountInPlanks = "1000"), edge(1).copy(estimatedAmountOutPlanks = "2000")),
        )
        val next = SwapStepLocal(swapId = "swap", id = "2", position = 1, type = SwapStepLocal.Type.ON_CHAIN, route = listOf(edge(2)))
        val saved = MutableStateFlow(SwapWithDetails(swap = swap, steps = listOf(batch, next), orderLinks = emptyList()))
        whenever(swapSource.observeSwap(7, "swap")).thenReturn(saved)
        val output = createHistoryAsset(id = FullChainAssetId(chainId = "pay", assetId = 2), symbol = "OUT", precision = 2)
        val chain = mock(Chain::class.java)
        whenever(chain.assetsById).thenReturn(mapOf(2 to requireNotNull(output.chainAsset)))
        chains.value = mapOf("pay" to chain)
        val execution = savedExecution("started").copy(
            state = SwapStepExecutionLocal.State.SIGNING,
            amountInPlanks = "1100",
            estimatedAmountOutPlanks = "2099",
            confirmedFees = listOf(
                routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.SUBMISSION, amount = "7"),
                routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.SERVICE_COMMISSION, amount = "99"),
            ),
            signedHash = null,
            blockHash = null,
            receivedAmountInPlanks = null,
        )

        for (state in listOf(SwapStepExecutionLocal.State.SIGNING, SwapStepExecutionLocal.State.NOT_SUBMITTED)) {
            val started = batch.copy(execution = execution.copy(state = state))
            saved.value = SwapWithDetails(swap = swap, steps = listOf(started, next), orderLinks = emptyList())
            val record = requireNotNull(repository.observeDetails(7, "swap").first())
            assertEquals(BigInteger.valueOf(1000), record.steps.first().estimatedAmountInPlanks)
            assertEquals(SwapHistoryReceive.Estimated(BigDecimal("20.00")), record.stepReceive(0))
            assertEquals(listOf(historyFee(type = SwapFeeType.NETWORK, amount = 7)), record.steps.first().networkFees)
        }

        val older = batch.copy(route = listOf(edge(0), edge(1)), execution = execution)
        saved.value = SwapWithDetails(swap = swap, steps = listOf(older, next), orderLinks = emptyList())
        val olderRecord = requireNotNull(repository.observeDetails(7, "swap").first())
        assertEquals(SwapHistoryReceive.Unknown, olderRecord.stepReceive(0))
    }

    @Test
    fun `cross-chain fees retain execution before delivery and distinguish full asset IDs`() = runTest {
        val original = savedSwap()
        val executionAsset = AssetAndChainId(chainId = "destination", assetId = 0)
        val deliveryAsset = AssetAndChainId(chainId = "pay", assetId = 1)
        val fees = listOf(
            routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.PAID_BY_ACCOUNT, amount = "3"),
            routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.PAID_BY_ACCOUNT, amount = "4").copy(asset = deliveryAsset),
            routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.PAID_FROM_AMOUNT, amount = "5").copy(asset = executionAsset),
            routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.SUBMISSION, amount = "2"),
            routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.SUBMISSION, amount = "7"),
            routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.PAID_FROM_AMOUNT, amount = "6").copy(asset = executionAsset),
            routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.SERVICE_COMMISSION, amount = "99"),
        )
        val saved = SwapWithDetails(swap = original.swap.copy(confirmedFees = fees), steps = original.steps, orderLinks = emptyList())
        whenever(swapSource.observeSwap(7, "swap")).thenReturn(flowOf(saved))

        val record = requireNotNull(repository.observeDetails(7, "swap").first())

        assertEquals(
            listOf(
                historyFee(type = SwapFeeType.NETWORK, amount = 9),
                historyFee(type = SwapFeeType.CROSS_CHAIN, amount = 11, chainId = "destination"),
                historyFee(type = SwapFeeType.CROSS_CHAIN, amount = 3),
                historyFee(type = SwapFeeType.CROSS_CHAIN, amount = 4, assetId = 1),
            ),
            record.steps.single().networkFees,
        )
    }

    @Test
    fun `execution fees override only their step and empty execution fees fall back to saved confirmation`() = runTest {
        val original = savedSwap()
        val savedFees = listOf(
            routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.SUBMISSION, amount = "2"),
            routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.PAID_FROM_AMOUNT, amount = "3"),
            routeFee(segmentIndex = 1, kind = SwapFeeLocal.Kind.SUBMISSION, amount = "4"),
        )
        val first = original.steps.single().copy(
            execution = savedExecution("first").copy(
                confirmedFees = listOf(
                    routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.SUBMISSION, amount = "5"),
                    routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.PAID_FROM_AMOUNT, amount = "6"),
                    routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.SERVICE_COMMISSION, amount = "99"),
                    routeFee(segmentIndex = 1, kind = SwapFeeLocal.Kind.SUBMISSION, amount = "88"),
                ),
            ),
        )
        val second = first.copy(id = "1", position = 1, route = listOf(edge(1)), execution = savedExecution("second"))
        val swap = original.swap.copy(confirmedFees = savedFees)
        val saved = MutableStateFlow(SwapWithDetails(swap = swap, steps = listOf(second, first), orderLinks = emptyList()))
        whenever(swapSource.observeSwap(7, "swap")).thenReturn(saved)

        val record = requireNotNull(repository.observeDetails(7, "swap").first())

        assertEquals(
            listOf(historyFee(type = SwapFeeType.NETWORK, amount = 5), historyFee(type = SwapFeeType.CROSS_CHAIN, amount = 6)),
            record.steps.first().networkFees,
        )
        assertEquals(listOf(historyFee(type = SwapFeeType.NETWORK, amount = 4)), record.steps.last().networkFees)
        assertEquals(BigInteger.valueOf(2), record.submissionFees[0]?.amount)
        assertEquals(BigInteger.valueOf(4), record.submissionFees[1]?.amount)

        val unrelatedFees = listOf(routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.SUBMISSION, amount = "88"))
        val commissionOnly = listOf(routeFee(segmentIndex = 1, kind = SwapFeeLocal.Kind.SERVICE_COMMISSION, amount = "99"))
        for (executionFees in listOf(unrelatedFees, commissionOnly)) {
            val execution = savedExecution("second").copy(confirmedFees = executionFees)
            saved.value = SwapWithDetails(swap = swap, steps = listOf(first, second.copy(execution = execution)), orderLinks = emptyList())
            val updated = requireNotNull(repository.observeDetails(7, "swap").first())
            assertEquals(listOf(historyFee(type = SwapFeeType.NETWORK, amount = 4)), updated.steps.last().networkFees)
        }
    }

    @Test
    fun `EIP-1559 deposit history shows the reviewed estimate then payment and keeps the maximum for continuation`() = runTest {
        val link = SwapExchangerAOrderLinkLocal(metaId = 7, orderAttemptId = "deposit", swapId = "swap", stepId = "0")
        val original = savedSwap(listOf(link))
        val asset = createHistoryAsset(id = FullChainAssetId(chainId = "pay", assetId = 0), symbol = "ETH", precision = 18)
        val reviewed = EvmFee(
            gasLimit = 21_000.toBigInteger(),
            gasPricing = GasPricing.Eip1559(
                maxPriorityFeePerGas = BigInteger.ONE,
                maxFeePerGas = 19.toBigInteger(),
                expectedFeePerGas = BigInteger.TEN,
            ),
            submissionOrigin = SubmissionOrigin.singleOrigin(ByteArray(20) { 1 }),
            asset = requireNotNull(asset.chainAsset),
        )
        val params = CreateSwapHistoryEntryParams(
            id = "swap",
            metaAccountId = 7,
            amountIn = BigDecimal.ONE,
            estimatedAmountOut = BigDecimal.TEN,
            requestedAmount = BigDecimal.ONE,
            direction = SwapDirection.SPECIFIED_IN,
            slippage = 0.01,
            confirmedAt = 1,
            steps = mapSwapStepsToCreateParams(original.steps),
            fees = SubmissionOnlyAtomicSwapOperationFee(reviewed).historyFees(segmentIndex = 0),
        )
        repository.save(params)

        val captor = ArgumentCaptor.forClass(SwapLocal::class.java)
        verify(swapSource).save(captor.capture() ?: original.swap, eq(original.steps))
        val swap = captor.value
        val converters = SwapConverters(Gson())
        fun stored(fees: List<SwapFeeLocal>) = SwapWithDetails(
            swap = swap.copy(confirmedFees = converters.toFees(converters.fromFees(fees))),
            steps = original.steps,
            orderLinks = original.orderLinks,
        )

        val saved = MutableStateFlow(stored(swap.confirmedFees))
        val key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString(link.orderAttemptId))
        val execution = mock(ExternalSwapExecution::class.java)
        whenever(execution.signedHash).thenReturn("hash")
        whenever(orderRepository.observeHistoryState(key)).thenReturn(flowOf(ExternalSwapHistoryState.Created(execution)))
        whenever(swapSource.observeSwap(7, "swap")).thenReturn(saved)

        val before = requireNotNull(repository.observeDetails(7, "swap").first())
        val estimate = historyFee(type = SwapFeeType.NETWORK, amount = 210_000)
        assertEquals(listOf(estimate), before.steps.single().networkFees)
        assertEquals(399_000.toBigInteger(), before.submissionFees[0]?.amount)

        val payment = SwapFeeLocal.Payment(transactionHash = "hash", amountInPlanks = "168000")
        saved.value = stored(listOf(swap.confirmedFees.single().copy(payment = payment)))
        val after = requireNotNull(repository.observeDetails(7, "swap").first())
        val paid = historyFee(type = SwapFeeType.NETWORK, amount = 168_000).copy(isEstimated = false)
        assertEquals(listOf(paid), after.steps.single().networkFees)
        assertEquals(before.submissionFees, after.submissionFees)
    }

    @Test
    fun `legacy fee JSON without a display amount uses the original estimate and continuation reserve`() = runTest {
        val original = savedSwap()
        val json = """[{"segmentIndex":0,"asset":{"chainId":"pay","assetId":0},"amountInPlanks":"19","kind":"SUBMISSION"}]"""
        val swap = original.swap.copy(confirmedFees = SwapConverters(Gson()).toFees(json))
        val saved = SwapWithDetails(swap = swap, steps = original.steps, orderLinks = emptyList())
        whenever(swapSource.observeSwap(7, "swap")).thenReturn(flowOf(saved))

        val record = requireNotNull(repository.observeDetails(7, "swap").first())

        assertEquals(listOf(historyFee(type = SwapFeeType.NETWORK, amount = 19)), record.steps.single().networkFees)
        assertEquals(BigInteger.valueOf(19), record.submissionFees[0]?.amount)
    }

    @Test
    fun `payment replaces only the matching execution fee and preserves continuation terms`() = runTest {
        val original = savedSwap()
        val estimate = routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.SUBMISSION, amount = "19")
        val execution = savedExecution("batch").copy(confirmedFees = listOf(estimate.copy(amountInPlanks = "17")))
        val step = original.steps.single().copy(execution = execution)
        val paid = estimate.copy(payment = SwapFeeLocal.Payment(transactionHash = "hash-batch", amountInPlanks = "7"))
        val swap = original.swap.copy(confirmedFees = listOf(estimate))
        val saved = MutableStateFlow(SwapWithDetails(swap = swap, steps = listOf(step), orderLinks = emptyList()))
        whenever(swapSource.observeSwap(7, "swap")).thenReturn(saved)
        whenever(swapSource.findSwap("swap")).thenReturn(saved.value)
        whenever(paidFeeSource.paidFees(step, swap.confirmedFees, null)).thenReturn(listOf(paid))

        val before = requireNotNull(repository.observeDetails(7, "swap").first())
        assertEquals(listOf(historyFee(type = SwapFeeType.NETWORK, amount = 17)), before.steps.single().networkFees)
        repository.refreshPaidFees(before, listOf(0))
        verify(swapSource).recordPaidFees(7, "swap", listOf(paid))

        val settled = swap.copy(confirmedFees = listOf(paid))
        saved.value = SwapWithDetails(swap = settled, steps = listOf(step), orderLinks = emptyList())
        val after = requireNotNull(repository.observeDetails(7, "swap").first())
        val actual = historyFee(type = SwapFeeType.NETWORK, amount = 7).copy(isEstimated = false)
        assertEquals(listOf(actual), after.steps.single().networkFees)
        assertEquals(BigInteger.valueOf(19), after.submissionFees[0]?.amount)

        val other = step.copy(execution = execution.copy(signedHash = "other"))
        saved.value = SwapWithDetails(swap = settled, steps = listOf(other), orderLinks = emptyList())
        assertEquals(before.steps.single().networkFees, repository.observeDetails(7, "swap").first()?.steps?.single()?.networkFees)
    }

    @Test
    fun `a missing receipt cannot discard a proven fee from another step`() = runTest {
        val original = savedSwap()
        val first = original.steps.single().copy(execution = savedExecution("first"))
        val second = first.copy(id = "1", position = 1, execution = savedExecution("second"))
        val estimate = routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.SUBMISSION, amount = "2")
        val swap = original.swap.copy(confirmedFees = listOf(estimate, estimate.copy(segmentIndex = 1)))
        val saved = SwapWithDetails(swap = swap, steps = listOf(first, second), orderLinks = emptyList())
        val paid = estimate.copy(payment = SwapFeeLocal.Payment(transactionHash = "hash-first", amountInPlanks = "1"))
        whenever(swapSource.findSwap("swap")).thenReturn(saved)
        whenever(swapSource.observeSwap(7, "swap")).thenReturn(flowOf(saved))
        whenever(paidFeeSource.paidFees(first, swap.confirmedFees, null)).thenReturn(listOf(paid))
        whenever(paidFeeSource.paidFees(second, swap.confirmedFees, null)).thenReturn(emptyList())
        val record = requireNotNull(repository.observeDetails(7, "swap").first())

        repository.refreshPaidFees(record, listOf(0, 1))

        verify(swapSource).recordPaidFees(7, "swap", listOf(paid))
    }

    @Test
    fun `mixed cross-chain amounts in the same asset remain estimated until both are known`() = runTest {
        val original = savedSwap()
        val step = original.steps.single().copy(execution = savedExecution("batch"))
        val payment = SwapFeeLocal.Payment(transactionHash = "hash-batch", amountInPlanks = "7")
        val delivery = routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.PAID_BY_ACCOUNT, amount = "12").copy(payment = payment)
        val execution = routeFee(segmentIndex = 0, kind = SwapFeeLocal.Kind.PAID_FROM_AMOUNT, amount = "4")
        val swap = original.swap.copy(confirmedFees = listOf(delivery, execution))
        val saved = MutableStateFlow(SwapWithDetails(swap = swap, steps = listOf(step), orderLinks = emptyList()))
        whenever(swapSource.observeSwap(7, "swap")).thenReturn(saved)

        val partial = requireNotNull(repository.observeDetails(7, "swap").first())
        assertEquals(listOf(historyFee(type = SwapFeeType.CROSS_CHAIN, amount = 11)), partial.steps.single().networkFees)

        val settled = swap.copy(confirmedFees = listOf(delivery, execution.copy(payment = payment.copy(amountInPlanks = "0"))))
        saved.value = SwapWithDetails(swap = settled, steps = listOf(step), orderLinks = emptyList())
        val full = requireNotNull(repository.observeDetails(7, "swap").first())
        assertEquals(listOf(historyFee(type = SwapFeeType.CROSS_CHAIN, amount = 7).copy(isEstimated = false)), full.steps.single().networkFees)
    }

    private fun historyFee(type: SwapFeeType, amount: Long, chainId: String = "pay", assetId: Int = 0) = SwapHistoryStep.NetworkFee(
        type = type,
        amount = FullChainAssetId(chainId = chainId, assetId = assetId).withAmount(BigInteger.valueOf(amount)),
    )

    private fun routeFee(segmentIndex: Int, kind: SwapFeeLocal.Kind, amount: String) = SwapFeeLocal(
        segmentIndex = segmentIndex,
        asset = AssetAndChainId(chainId = "pay", assetId = 0),
        amountInPlanks = amount,
        kind = kind,
        executingAccount = null,
        signingAccount = null,
    )

    @Test
    fun `history resolves metadata reactively without dropping records for missing assets`() = runTest {
        val original = savedSwap()
        val saved = SwapWithDetails(
            swap = original.swap,
            steps = listOf(original.steps.single().copy(execution = savedExecution("completed"))),
            orderLinks = emptyList(),
        )
        whenever(swapSource.observeSwap(7, "swap")).thenReturn(flowOf(saved))
        val records = mutableListOf<SwapHistoryRecord?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repository.observeDetails(7, "swap").collect(records::add) }
        runCurrent()
        assertEquals(SwapHistoryRecord.Status.COMPLETED, records.last()?.status)
        assertEquals(SwapHistoryReceive.Unknown, records.last()?.receive)

        val asset = createHistoryAsset(id = FullChainAssetId(chainId = "pay", assetId = 1), symbol = "HDX", precision = 2)
        val chain = mock(Chain::class.java)
        whenever(chain.assetsById).thenReturn(mapOf(1 to requireNotNull(asset.chainAsset)))
        chains.value = mapOf("pay" to chain)
        runCurrent()
        assertEquals(SwapHistoryReceive.Received(BigDecimal("0.02")), records.last()?.receive)
        assertEquals(asset.chainAsset, records.last()?.steps?.single()?.assetOut?.chainAsset)

        chains.value = emptyMap()
        runCurrent()
        assertEquals(SwapHistoryReceive.Unknown, records.last()?.receive)
        assertEquals("swap", records.last()?.id?.swapId)
    }

    private fun savedExecution(id: String) = SwapStepExecutionLocal(
        sessionId = id,
        confirmedFees = emptyList(),
        chainId = "pay",
        createdAt = 1,
        state = SwapStepExecutionLocal.State.COMPLETED,
        amountInPlanks = "1",
        estimatedAmountOutPlanks = "2",
        limitInPlanks = "1",
        specifiedIn = true,
        signedHash = "hash-$id",
        blockHash = "block-$id",
        receivedAmountInPlanks = "2",
        executingAccount = null,
        signingAccount = null,
        executionType = SwapStepExecutionLocal.ExecutionType.IMMEDIATE,
    )

    private fun savedSwap(links: List<SwapExchangerAOrderLinkLocal> = emptyList()): SwapWithDetails {
        val swap = SwapLocal(
            metaId = 7,
            id = "swap",
            amountIn = "1",
            estimatedAmountOut = "2",
            createdAt = 1,
            requestedAmount = "1",
            specifiedIn = true,
            slippage = 0.01,
            confirmedFees = emptyList(),
        )
        val type = if (links.isEmpty()) SwapStepLocal.Type.ON_CHAIN else SwapStepLocal.Type.EXCHANGER_A
        val routeEdge = edge(0).copy(exchangeType = if (links.isEmpty()) SwapExchangeTypeLocal.HYDRATION else SwapExchangeTypeLocal.EXCHANGER_A)
        val step = SwapStepLocal(swapId = "swap", id = "0", position = 0, type = type, route = listOf(routeEdge))
        return SwapWithDetails(swap = swap, steps = listOf(step), orderLinks = links)
    }

    private fun edge(index: Int) = SwapRouteEdgeLocal(
        exchangeType = SwapExchangeTypeLocal.HYDRATION,
        assetIn = AssetAndChainId(chainId = "pay", assetId = index),
        assetOut = AssetAndChainId(chainId = "pay", assetId = index + 1),
        poolId = null,
    )
}
