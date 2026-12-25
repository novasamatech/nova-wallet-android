package io.novafoundation.nova.feature_swap_impl.domain.swap

import android.util.Log
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_impl.data.repository.SwapHistoryRepository
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.createHistoryAsset
import io.novafoundation.nova.feature_wallet_api.data.repository.UsdRateRepository
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.argThat
import io.novafoundation.nova.test_shared.whenever
import java.io.IOException
import java.math.BigDecimal
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions

class ExternalSwapOrderAnalyticsTest {

    private val dot = createHistoryAsset(FullChainAssetId("polkadot", 0), "DOT", 10)

    private val hdx = createHistoryAsset(FullChainAssetId("hydration", 0), "HDX", 12)

    private val btc = createHistoryAsset(FullChainAssetId("bitcoin", 0), "BTC", 8)

    private val exchange = SwapHistoryStep.ExchangerA(route = listOf(edge(dot, btc)), attempts = emptyList())

    private val analyticsService = mock(AnalyticsService::class.java)

    private val historyRepository = mock(SwapHistoryRepository::class.java)

    private val usdRateRepository = mock(UsdRateRepository::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val analytics = ExternalSwapOrderAnalytics(
        analyticsService = analyticsService,
        historyRepository = historyRepository,
        usdRateRepository = usdRateRepository,
        chainRegistry = chainRegistry,
    )

    private val direct = mapOf(
        "asset_in" to "DOT",
        "asset_out" to "BTC",
        "network_in" to "Polkadot",
        "network_out" to "Bitcoin",
        "amount_bucket" to "10_to_100",
        "route_kind" to "exchanger",
    )

    @Before
    fun setUp() = runTest {
        for ((id, name) in mapOf("polkadot" to "Polkadot", "hydration" to "Hydration", "bitcoin" to "Bitcoin")) {
            val chain = mock(Chain::class.java)
            whenever(chain.name).thenReturn(name)
            whenever(chainRegistry.getChain(id)).thenReturn(chain)
        }
        whenever(usdRateRepository.getUsdRate(requireNotNull(dot.chainAsset))).thenReturn(BigDecimal("5"))
    }

    @Test
    fun `order creation and its deposit are separate events without identifiers`() = runTest {
        save(exchange)

        analytics.orderCreated(WALLET, SWAP)
        analytics.depositSent(WALLET, SWAP)

        verifyTracked("swap_exchanger_order_created", direct)
        verifyTracked("swap_exchanger_deposit_sent", direct)
        verifyNoMoreInteractions(analyticsService)
    }

    @Test
    fun `a completed order reports its final status and the swap completion`() = runTest {
        save(exchange)

        analytics.orderSettled(WALLET, settled(SettledExternalOrder.Result.COMPLETED))

        verifyTracked("swap_exchanger_order_final", direct + mapOf("status" to "completed", "duration_bucket" to "1m_to_5m"))
        verifyTracked("swap_completed", direct + ("duration_bucket" to "1m_to_5m"))
        verifyNoMoreInteractions(analyticsService)
    }

    @Test
    fun `an order that did not pay out fails the swap only after a deposit`() = runTest {
        save(exchange)
        val results = mapOf(
            SettledExternalOrder.Result.REFUNDED to "refunded",
            SettledExternalOrder.Result.FAILED to "failed",
            SettledExternalOrder.Result.EXPIRED to "expired",
        )
        for ((result, status) in results) {
            clearInvocations(analyticsService)
            analytics.orderSettled(WALLET, settled(result))
            verifyTracked("swap_exchanger_order_final", direct + mapOf("status" to status, "duration_bucket" to "1m_to_5m"))
            verifyTracked("swap_failed", mapOf("reason" to "unknown", "route_kind" to "exchanger"))
            verifyNoMoreInteractions(analyticsService)
        }

        clearInvocations(analyticsService)
        analytics.orderSettled(WALLET, settled(SettledExternalOrder.Result.EXPIRED).copy(depositSent = false, durationMillis = null))
        verifyTracked("swap_exchanger_order_final", direct + ("status" to "expired"))
        verifyNoMoreInteractions(analyticsService)
    }

    @Test
    fun `a mixed route reports the assets of the whole swap`() = runTest {
        val onChain = SwapHistoryStep.OnChain(route = listOf(edge(hdx, dot)), execution = null)
        save(onChain, exchange)

        analytics.orderCreated(WALLET, SWAP)

        val expected = direct + mapOf("asset_in" to "HDX", "network_in" to "Hydration", "amount_bucket" to "unknown", "route_kind" to "mixed")
        verifyTracked("swap_exchanger_order_created", expected)
    }

    @Test
    fun `an analytics failure never reaches the deposit`() = runTest {
        whenever(historyRepository.observeDetails(WALLET, SWAP)).thenReturn(flow { throw IOException("private detail") })

        mockStatic(Log::class.java).use { analytics.depositSent(WALLET, SWAP) }

        verifyNoInteractions(analyticsService)
    }

    private fun verifyTracked(name: String, properties: Map<String, Any>) {
        verify(analyticsService).track(argThat { it.name == name && it.properties == properties })
    }

    private fun settled(result: SettledExternalOrder.Result): SettledExternalOrder {
        return SettledExternalOrder(swapId = SWAP, result = result, depositSent = true, durationMillis = 120_000)
    }

    private fun save(vararg steps: SwapHistoryStep) {
        val record = SwapHistoryRecord(
            id = SwapHistoryItemId(metaAccountId = WALLET, swapId = SWAP),
            amountIn = BigDecimal.TEN,
            estimatedAmountOut = BigDecimal.ONE,
            createdAt = 1,
            steps = steps.toList(),
        )
        whenever(historyRepository.observeDetails(WALLET, SWAP)).thenReturn(flowOf(record))
    }

    private fun edge(from: SwapHistoryStep.Asset, to: SwapHistoryStep.Asset) = SwapHistoryStep.RouteEdge(
        exchangeType = SwapExchangeType.EXCHANGER_A,
        assetIn = from,
        assetOut = to,
        poolId = null,
    )
}

private const val WALLET = 7L

private const val SWAP = "swap"
