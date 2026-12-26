package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.feature_swap_impl.data.SwapHistoryPriceSource
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalToken
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountModel
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.test_shared.whenever
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

@OptIn(ExperimentalCoroutinesApi::class)
class SwapHistoryDetailsProviderTest {

    private val historyInteractor = mock(SwapHistoryInteractor::class.java)

    private val detailsFormatter = mock(SwapHistoryDetailsFormatter::class.java)

    private val accountsFormatter = mock(SwapHistoryAccountsFormatter::class.java)

    private val amountsFormatter = mock(SwapHistoryAmountsFormatter::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val priceSource = mock(SwapHistoryPriceSource::class.java)

    private val record: SwapHistoryRecord = mock(SwapHistoryRecord::class.java)

    private val asset = mock(Chain.Asset::class.java)

    private val request = SwapHistoryPriceSource.Request(asset = asset, timestampMillis = 1_000)

    private val token = mock(HistoricalToken::class.java)

    private val records = MutableStateFlow<SwapHistoryRecord?>(record)

    private val chains = emptyMap<String, Chain>()

    private val prices = MutableSharedFlow<Map<SwapHistoryPriceSource.Request, HistoricalToken>>(extraBufferCapacity = 1)

    private val accounts = listOf(SwapHistoryDetailsModel.Row(title = 1, value = "Saved wallet"))

    private val initial = mock(SwapHistoryDetailsModel::class.java)

    private val priced = mock(SwapHistoryDetailsModel::class.java)

    private val provider = SwapHistoryDetailsProvider(
        historyInteractor = historyInteractor,
        detailsFormatter = detailsFormatter,
        chainRegistry = chainRegistry,
        accountsFormatter = accountsFormatter,
        amountsFormatter = amountsFormatter,
        priceSource = priceSource,
    )

    @Before
    fun setup() = runTest {
        whenever(historyInteractor.observeHistoryDetails(metaAccountId = 7, swapId = "swap")).thenReturn(records)
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(chains))
        whenever(accountsFormatter.format(record, chains)).thenReturn(accounts)
        whenever(amountsFormatter.requests(record, chains)).thenReturn(listOf(request))
        whenever(priceSource.observe(listOf(request))).thenReturn(prices)
        whenever(detailsFormatter.format(eq(record), eq(chains), eq(accounts), eq(emptyMap()), anyLong())).thenReturn(initial)
        whenever(detailsFormatter.format(eq(record), eq(chains), eq(accounts), eq(mapOf(request to token)), anyLong())).thenReturn(priced)
        whenever(initial.amount).thenReturn(AmountModel(token = "1 DOT", fiat = null))
        whenever(priced.amount).thenReturn(AmountModel(token = "1 DOT", fiat = "$2"))
    }

    @Test
    fun `details appear before any price response and historical fiat arrives afterwards`() = runTest {
        val states = mutableListOf<SwapHistoryDetailsModel?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            provider.observeDetails(metaAccountId = 7, swapId = "swap").toList(states)
        }
        runCurrent()

        assertEquals(listOf(initial), states)
        assertNull(states.single()?.amount?.fiat)

        prices.emit(emptyMap())
        runCurrent()
        assertEquals(listOf(initial), states)

        prices.emit(mapOf(request to token))
        runCurrent()

        assertEquals(listOf(initial, priced), states)
        assertEquals("$2", states.last()?.amount?.fiat)
        verify(detailsFormatter).format(eq(record), eq(chains), eq(accounts), eq(mapOf(request to token)), anyLong())
    }

    @Test
    fun `deleted details clear the screen and stop consuming the old price stream`() = runTest {
        val states = mutableListOf<SwapHistoryDetailsModel?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            provider.observeDetails(metaAccountId = 7, swapId = "swap").toList(states)
        }
        runCurrent()
        assertEquals(1, prices.subscriptionCount.value)

        records.value = null
        runCurrent()

        assertEquals(listOf(initial, null), states)
        assertEquals(0, prices.subscriptionCount.value)
        prices.emit(mapOf(request to token))
        runCurrent()
        assertEquals(listOf(initial, null), states)
    }

    @Test
    fun `a newer snapshot owns its price stream and rejects updates from the previous snapshot`() = runTest {
        val replacement: SwapHistoryRecord = mock(SwapHistoryRecord::class.java)
        val replacementRequest = SwapHistoryPriceSource.Request(asset = asset, timestampMillis = 2_000)
        val replacementPrices = MutableSharedFlow<Map<SwapHistoryPriceSource.Request, HistoricalToken>>(extraBufferCapacity = 1)
        val replacementInitial = mock(SwapHistoryDetailsModel::class.java)
        val replacementPriced = mock(SwapHistoryDetailsModel::class.java)
        whenever(accountsFormatter.format(replacement, chains)).thenReturn(accounts)
        whenever(amountsFormatter.requests(replacement, chains)).thenReturn(listOf(replacementRequest))
        whenever(priceSource.observe(listOf(replacementRequest))).thenReturn(replacementPrices)
        whenever(detailsFormatter.format(eq(replacement), eq(chains), eq(accounts), eq(emptyMap()), anyLong())).thenReturn(replacementInitial)
        whenever(detailsFormatter.format(eq(replacement), eq(chains), eq(accounts), eq(mapOf(replacementRequest to token)), anyLong()))
            .thenReturn(replacementPriced)
        val states = mutableListOf<SwapHistoryDetailsModel?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            provider.observeDetails(metaAccountId = 7, swapId = "swap").toList(states)
        }
        runCurrent()

        records.value = replacement
        runCurrent()

        assertEquals(listOf(initial, replacementInitial), states)
        assertEquals(0, prices.subscriptionCount.value)
        assertEquals(1, replacementPrices.subscriptionCount.value)
        prices.emit(mapOf(request to token))
        runCurrent()
        assertSame(replacementInitial, states.last())

        replacementPrices.emit(mapOf(replacementRequest to token))
        runCurrent()

        assertEquals(listOf(initial, replacementInitial, replacementPriced), states)
        verify(detailsFormatter).format(eq(replacement), eq(chains), eq(accounts), eq(mapOf(replacementRequest to token)), anyLong())
    }

    @Test
    fun `details without a timestamp or known assets do not subscribe to prices`() = runTest {
        whenever(amountsFormatter.requests(record, chains)).thenReturn(emptyList())
        val states = mutableListOf<SwapHistoryDetailsModel?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            provider.observeDetails(metaAccountId = 7, swapId = "swap").toList(states)
        }
        runCurrent()

        assertEquals(listOf(initial), states)
        verifyNoInteractions(priceSource)
        verify(detailsFormatter).format(eq(record), eq(chains), eq(accounts), eq(emptyMap()), anyLong())
    }
}
