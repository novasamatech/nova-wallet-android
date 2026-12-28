package io.novafoundation.nova.feature_swap_impl.data

import android.util.Log
import io.novafoundation.nova.feature_currency_api.domain.interfaces.CurrencyRepository
import io.novafoundation.nova.feature_currency_api.domain.model.Currency
import io.novafoundation.nova.feature_swap_impl.data.SwapHistoryPriceSource.Request
import io.novafoundation.nova.feature_wallet_api.domain.ArbitraryTokenUseCase
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalCoinRate
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalToken
import io.novafoundation.nova.feature_wallet_api.domain.model.Token
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.whenever
import java.math.BigDecimal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SwapHistoryPriceSourceTest {

    private val usd = currency(id = 0, code = "USD")

    private val eur = currency(id = 1, code = "EUR")

    private val selectedCurrency = MutableStateFlow(usd)

    private val currencyRepository = mock(CurrencyRepository::class.java)

    private val asset = mock(Chain.Asset::class.java)

    private val arbitraryTokenUseCase = FakeTokenUseCase()

    private val source = SwapHistoryPriceSource(
        arbitraryTokenUseCase = arbitraryTokenUseCase,
        currencyRepository = currencyRepository,
    )

    @Before
    fun setup() = runTest {
        whenever(asset.id).thenReturn(0)
        whenever(asset.chainId).thenReturn("chain")
        whenever(currencyRepository.observeSelectCurrency()).thenReturn(selectedCurrency)
        whenever(currencyRepository.getSelectedCurrency()).thenAnswer { selectedCurrency.value }
        arbitraryTokenUseCase.load = { chainAsset, at -> token(chainAsset, at, selectedCurrency.value) }
    }

    @Test
    fun `initial empty prices never wait for the first request`() = runTest {
        val gate = CompletableDeferred<Unit>()
        arbitraryTokenUseCase.load = { chainAsset, at ->
            gate.await()
            token(chainAsset, at, usd)
        }

        val initial = source.observe(listOf(Request(asset = asset, timestampMillis = 1_000))).first()

        assertTrue(initial.isEmpty())
        assertFalse(gate.isCompleted)
    }

    @Test
    fun `same asset and whole second share results across records and recollections`() = runTest {
        val first = Request(asset = asset, timestampMillis = 1_000)
        val second = Request(asset = asset, timestampMillis = 1_999)
        val states = source.observe(listOf(first, second, first)).take(3).toList()

        assertTrue(states.first().isEmpty())
        assertEquals(setOf(first, second), states.last().keys)
        assertEquals(listOf(asset to 1.seconds), arbitraryTokenUseCase.calls)
        assertEquals(states.last(), source.observe(listOf(first, second)).first())
        assertEquals(1, arbitraryTokenUseCase.calls.size)
    }

    @Test
    fun `missing rates are retried without reloading previously priced assets`() = runTest {
        val noPrice = Request(asset = asset, timestampMillis = 1_000)
        val priced = Request(asset = asset, timestampMillis = 2_000)
        arbitraryTokenUseCase.load = { chainAsset, at ->
            if (at == 1.seconds) HistoricalToken(currency = usd, coinRate = null, configuration = chainAsset) else token(chainAsset, at, usd)
        }

        val state = source.observe(listOf(noPrice, priced)).first { priced in it }
        arbitraryTokenUseCase.load = { chainAsset, at -> token(chainAsset, at, usd) }
        val repeated = source.observe(listOf(noPrice, priced)).take(2).toList()

        assertFalse(noPrice in state)
        assertEquals(state, repeated.first())
        assertEquals(setOf(noPrice, priced), repeated.last().keys)
        assertEquals(listOf(asset to 1.seconds, asset to 2.seconds, asset to 1.seconds), arbitraryTokenUseCase.calls)
    }

    @Test
    fun `currency change clears old rates and returning to a currency reuses its cached result`() = runTest {
        val request = Request(asset = asset, timestampMillis = 1_000)
        val states = mutableListOf<Map<Request, HistoricalToken>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { source.observe(listOf(request)).toList(states) }
        runCurrent()

        selectedCurrency.value = eur
        runCurrent()

        assertEquals(listOf(null, usd.id, null, eur.id), states.map { it[request]?.currency?.id })
        selectedCurrency.value = usd
        runCurrent()
        assertEquals(usd, states.last().getValue(request).currency)
        assertEquals(2, arbitraryTokenUseCase.calls.size)
    }

    @Test
    fun `a cancelled read that swallows cancellation cannot publish or cache the old currency`() = runTest {
        val request = Request(asset = asset, timestampMillis = 1_000)
        val gate = CompletableDeferred<Unit>()
        arbitraryTokenUseCase.load = { chainAsset, at ->
            val currency = selectedCurrency.value
            if (currency == usd) withContext(NonCancellable) { gate.await() }
            token(chainAsset, at, currency)
        }
        val states = mutableListOf<Map<Request, HistoricalToken>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { source.observe(listOf(request)).toList(states) }
        runCurrent()

        selectedCurrency.value = eur
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertEquals(eur, states.last().getValue(request).currency)
        assertTrue(states.none { it[request]?.currency == usd })
        selectedCurrency.value = usd
        runCurrent()
        assertEquals(3, arbitraryTokenUseCase.calls.size)
    }

    @Test
    fun `an optional price error leaves that record empty and allows the next record to load`() = runTest {
        val failed = Request(asset = asset, timestampMillis = 1_000)
        val priced = Request(asset = asset, timestampMillis = 2_000)
        arbitraryTokenUseCase.load = { chainAsset, at ->
            if (at == 1.seconds) error("Price unavailable")
            token(chainAsset, at, usd)
        }

        mockStatic(Log::class.java).use {
            val result = source.observe(listOf(failed, priced)).first { priced in it }
            assertFalse(failed in result)
            assertEquals(usd, result.getValue(priced).currency)
        }
    }

    @Test
    fun `resolved prices emit once after all cold requests finish`() = runTest {
        val first = Request(asset = asset, timestampMillis = 1_000)
        val second = Request(asset = asset, timestampMillis = 2_000)
        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()
        arbitraryTokenUseCase.load = { chainAsset, at ->
            if (at == 1.seconds) firstGate.await() else secondGate.await()
            token(chainAsset, at, usd)
        }
        val states = mutableListOf<Map<Request, HistoricalToken>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            source.observeResolved(listOf(first, second)).toList(states)
        }
        runCurrent()

        assertTrue(states.isEmpty())
        firstGate.complete(Unit)
        runCurrent()
        assertTrue(states.isEmpty())
        assertEquals(listOf(asset to 1.seconds, asset to 2.seconds), arbitraryTokenUseCase.calls)

        secondGate.complete(Unit)
        runCurrent()
        assertEquals(1, states.size)
        assertEquals(setOf(first, second), states.single().keys)
    }

    @Test
    fun `resolved prices finish with successful tokens when other rates fail or are missing`() = runTest {
        val failed = Request(asset = asset, timestampMillis = 1_000)
        val missing = Request(asset = asset, timestampMillis = 2_000)
        val priced = Request(asset = asset, timestampMillis = 3_000)
        arbitraryTokenUseCase.load = { chainAsset, at ->
            when (at) {
                1.seconds -> error("Price unavailable")
                2.seconds -> HistoricalToken(currency = usd, coinRate = null, configuration = chainAsset)
                else -> token(chainAsset, at, usd)
            }
        }

        mockStatic(Log::class.java).use {
            val states = source.observeResolved(listOf(failed, missing, priced)).take(1).toList()

            assertEquals(setOf(priced), states.single().keys)
            assertEquals(usd, states.single().getValue(priced).currency)
            assertEquals(listOf(asset to 1.seconds, asset to 2.seconds, asset to 3.seconds), arbitraryTokenUseCase.calls)
        }
    }

    @Test
    fun `resolved prices discard an interrupted currency before publishing the next snapshot`() = runTest {
        val first = Request(asset = asset, timestampMillis = 1_000)
        val second = Request(asset = asset, timestampMillis = 2_000)
        val gate = CompletableDeferred<Unit>()
        arbitraryTokenUseCase.load = { chainAsset, at ->
            val currency = selectedCurrency.value
            if (currency == usd && at == 2.seconds) withContext(NonCancellable) { gate.await() }
            token(chainAsset, at, currency)
        }
        val states = mutableListOf<Map<Request, HistoricalToken>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            source.observeResolved(listOf(first, second)).toList(states)
        }
        runCurrent()
        assertTrue(states.isEmpty())

        selectedCurrency.value = eur
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertEquals(1, states.size)
        assertEquals(setOf(first, second), states.single().keys)
        assertTrue(states.single().values.all { it.currency == eur })

        selectedCurrency.value = usd
        runCurrent()
        assertEquals(2, states.size)
        assertEquals(setOf(first, second), states.last().keys)
        assertTrue(states.last().values.all { it.currency == usd })
        assertEquals(5, arbitraryTokenUseCase.calls.size)
    }

    private fun token(asset: Chain.Asset, at: Duration, currency: Currency) = HistoricalToken(
        currency = currency,
        coinRate = HistoricalCoinRate(timestamp = at.inWholeSeconds, rate = BigDecimal.TEN),
        configuration = asset,
    )

    private fun currency(id: Int, code: String) = Currency(
        id = id,
        code = code,
        name = code,
        symbol = null,
        category = Currency.Category.FIAT,
        popular = true,
        coingeckoId = code.lowercase(),
        selected = true,
    )

    private class FakeTokenUseCase : ArbitraryTokenUseCase {

        val calls = mutableListOf<Pair<Chain.Asset, Duration>>()

        lateinit var load: suspend (Chain.Asset, Duration) -> HistoricalToken

        override suspend fun historicalToken(chainAsset: Chain.Asset, at: Duration): HistoricalToken {
            calls += chainAsset to at
            return load(chainAsset, at)
        }

        override fun historicalTokenFlow(chainAsset: Chain.Asset, at: Duration) = error("Not used")

        override suspend fun getToken(chainAssetId: FullChainAssetId): Token = error("Not used")
    }
}
