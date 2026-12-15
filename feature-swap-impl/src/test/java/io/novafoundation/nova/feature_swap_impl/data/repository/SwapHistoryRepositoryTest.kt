package io.novafoundation.nova.feature_swap_impl.data.repository

import io.novafoundation.nova.core_db.converters.SwapConverters
import com.google.gson.Gson
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapContinuation
import org.junit.Assert.assertTrue
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.core_db.model.SwapStepExecutionLocal
import io.novafoundation.nova.core_db.model.SwapRouteEdgeLocal
import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.feature_swap_impl.data.mapSwapStepsToLocal
import io.novafoundation.nova.feature_swap_impl.data.mapSwapStepsToCreateParams
import io.novafoundation.nova.feature_swap_impl.domain.history.CreateSwapHistoryEntryParams
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigDecimal
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.core_db.model.SwapExchangerAOrderLinkLocal
import io.novafoundation.nova.core_db.model.SwapExchangeTypeLocal
import io.novafoundation.nova.core_db.model.SwapLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.core_db.model.SwapWithDetails
import io.novafoundation.nova.feature_swap_impl.data.SwapSource
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderRepository
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.test_shared.whenever
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import kotlinx.coroutines.flow.MutableStateFlow
import io.novafoundation.nova.feature_swap_impl.domain.history.createHistoryAsset
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

class SwapHistoryRepositoryTest {

    private val swapSource = mock(SwapSource::class.java)

    private val orderRepository = mock(ExchangerAOrderRepository::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val chains = MutableStateFlow<Map<ChainId, Chain>>(emptyMap())

    private val repository = SwapHistoryRepository(swapSource = swapSource, orderRepository = orderRepository, chainRegistry = chainRegistry)

    init {
        whenever(chainRegistry.chainsById).thenReturn(chains)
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
