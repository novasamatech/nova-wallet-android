package io.novafoundation.nova.feature_swap_impl.presentation.main

import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.common.utils.Fraction.Companion.percents
import io.novafoundation.nova.common.view.ButtonState
import io.novafoundation.nova.feature_swap_impl.data.SwapTermsPreferences
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA.ExchangerAAssetExchange
import io.novafoundation.nova.feature_swap_impl.presentation.confirmation.SwapConfirmationAction
import io.novafoundation.nova.feature_swap_impl.presentation.confirmation.buttonState
import io.novafoundation.nova.feature_swap_impl.presentation.confirmation.confirmationAction
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionEstimate
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.OnChainSwapEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuoteArgs
import io.novafoundation.nova.feature_swap_api.presentation.state.DEFAULT_SLIPPAGE
import io.novafoundation.nova.feature_swap_api.presentation.state.SwapSettings
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.PathRoughFeeEstimation
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedEdge
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedPath
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetWithAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.Token
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.`when`
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.feature_swap_api.domain.model.routeId
import org.mockito.Mockito.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.math.BigInteger
import kotlin.time.Duration

@OptIn(ExperimentalCoroutinesApi::class)
class SwapFeeRefreshTest {

    private val assetIn = mock(Chain.Asset::class.java)

    private val assetOut = mock(Chain.Asset::class.java)

    private val token = mock(Token::class.java)

    private val edge = mock(OnChainSwapEdge::class.java)

    private val swapFee = mock(SwapFee::class.java)

    private val settings = SwapSettings(assetIn, assetOut, BigInteger.valueOf(100), SwapDirection.SPECIFIED_IN, DEFAULT_SLIPPAGE)

    private val quoteState = MutableStateFlow<QuotingState>(QuotingState.Default)

    private val startedAt = mutableListOf<Long>()

    private val completedFees = mutableListOf<SwapFeeSnapshot>()

    @Test
    fun `provider quote replaces pending on-chain fee estimation`() = runTest {
        startFeeLoading()
        quoteState.value = loadedQuote()
        runCurrent()
        advanceTimeBy(100)
        val deposit = mock(SwapGraphEdge::class.java)
        val mixed = loadedQuote(route = listOf(edge, deposit))
        assertEquals(SwapFormDetails.ON_CHAIN, quoteState.value.formDetails())
        assertEquals(SwapFormDetails.EXTERNAL, mixed.formDetails())
        assertEquals(SwapFormDetails.HIDDEN, QuotingState.Default.formDetails())
        assertNull(QuotingState.Loading.formDetails())
        quoteState.value = mixed
        advanceTimeBy(4_000)
        runCurrent()
        assertEquals(listOf(400L), startedAt)
        assertSame(mixed, completedFees.single().quote)
    }

    @Test
    fun `direct and mixed external quotes reach review with their matching fee`() {
        val source = FullChainAssetId("hydra", 0)
        val deposit = FullChainAssetId("hub", 0)
        val receive = FullChainAssetId("bittensor", 0)
        val external = mock(SwapGraphEdge::class.java)
        `when`(edge.from).thenReturn(source)
        `when`(edge.to).thenReturn(deposit)
        `when`(edge.exchangeId).thenReturn("cross-chain")
        `when`(external.from).thenReturn(deposit)
        `when`(external.to).thenReturn(receive)
        `when`(external.exchangeId).thenReturn(ExchangerAAssetExchange.EXCHANGE_ID)
        for (route in listOf(listOf(external), listOf(edge, external))) {
            val quote = loadedQuote(route = route)
            val ids = route.map { it.routeId() }
            `when`(swapFee.route).thenReturn(ids)
            val snapshot = SwapFeeSnapshot(quote, swapFee)

            assertTrue(snapshot.matchesQuote(quote))
            val reviewed = snapshot.toValidationPayload()
            assertSame(quote.quote, reviewed.swapQuote)
            assertSame(swapFee, reviewed.fee)
        }
    }

    @Test
    fun `confirm shows ChangeNOW terms on direct and mixed routes until consent is recorded`() {
        val preferences = mock(SwapTermsPreferences::class.java)
        val external = mock(SwapGraphEdge::class.java)
        `when`(external.exchangeId).thenReturn(ExchangerAAssetExchange.EXCHANGE_ID)
        val quotes = listOf(loadedQuote(route = listOf(external)).quote, loadedQuote(route = listOf(edge, external)).quote)

        for (quote in quotes) {
            val firstVisit = quote.confirmationAction(agreedForReview = false, preferences = preferences)
            assertEquals(SwapConfirmationAction.SHOW_TERMS, firstVisit)
            assertEquals(ButtonState.NORMAL, firstVisit.buttonState(loading = false, busy = false))

            val afterAgreement = quote.confirmationAction(agreedForReview = true, preferences = preferences)
            assertEquals(SwapConfirmationAction.UNAVAILABLE, afterAgreement)
            assertEquals(ButtonState.DISABLED, afterAgreement.buttonState(loading = false, busy = false))

            val reopened = quote.confirmationAction(agreedForReview = false, preferences = preferences)
            assertEquals(SwapConfirmationAction.SHOW_TERMS, reopened)
        }

        `when`(preferences.isAccepted(ExchangerAAssetExchange.EXCHANGE_ID)).thenReturn(true)
        for (quote in quotes) {
            assertEquals(SwapConfirmationAction.UNAVAILABLE, quote.confirmationAction(agreedForReview = false, preferences = preferences))
        }
        verify(preferences, never()).markAccepted(anyString())
    }

    @Test
    fun `on-chain confirms directly and other external providers cannot execute`() {
        val preferences = mock(SwapTermsPreferences::class.java)
        val otherProvider = mock(SwapGraphEdge::class.java)
        `when`(otherProvider.exchangeId).thenReturn("other-provider")

        val onChain = loadedQuote().quote.confirmationAction(agreedForReview = false, preferences = preferences)
        assertEquals(SwapConfirmationAction.EXECUTE, onChain)
        assertEquals(ButtonState.NORMAL, onChain.buttonState(loading = false, busy = false))
        val other = loadedQuote(route = listOf(otherProvider)).quote.confirmationAction(agreedForReview = false, preferences = preferences)
        assertEquals(SwapConfirmationAction.UNAVAILABLE, other)
        verify(preferences, never()).markAccepted(anyString())
    }

    @Test
    fun `loading or validation in progress prevents showing terms or starting execution`() {
        for (action in listOf(SwapConfirmationAction.SHOW_TERMS, SwapConfirmationAction.EXECUTE)) {
            assertEquals(ButtonState.DISABLED, action.buttonState(loading = true, busy = false))
            assertEquals(ButtonState.PROGRESS, action.buttonState(loading = false, busy = true))
        }
    }

    @Test
    fun `a fee for an on-chain route does not match the same pair through an external exchange`() {
        val pay = FullChainAssetId("a", 0)
        val receive = FullChainAssetId("b", 0)
        val external = mock(SwapGraphEdge::class.java)
        for (step in listOf(edge, external)) {
            `when`(step.from).thenReturn(pay)
            `when`(step.to).thenReturn(receive)
        }
        `when`(edge.exchangeId).thenReturn("on-chain")
        `when`(external.exchangeId).thenReturn("external")
        val originalRoute = listOf(edge.routeId())
        `when`(swapFee.route).thenReturn(originalRoute)

        val snapshot = SwapFeeSnapshot(loadedQuote(), swapFee)
        assertTrue(snapshot.matchesQuote(loadedQuote(output = 2_000)))
        assertFalse(snapshot.matchesQuote(loadedQuote(route = listOf(external))))
    }

    @Test
    fun `two second market updates allow three second fee to complete and refresh fees every ten seconds`() = runTest {
        startFeeLoading()
        repeat(12) { block ->
            quoteState.value = loadedQuote(output = 1_000L + block)
            runCurrent()
            advanceTimeBy(2_000)
        }
        runCurrent()

        assertEquals(listOf(300L, 10_300L, 20_300L), startedAt)
        assertEquals(3, completedFees.size)
        assertEquals(BigInteger.valueOf(1_010), completedFees.last().quote.quote.planksOut)
        assertEquals(BigInteger.valueOf(1_011), (quoteState.value as QuotingState.Loaded).quote.planksOut)
        assertTrue(completedFees.last().matchesInputs(settings, metaAccountId = 1))
    }

    @Test
    fun `unchanged market quote still refreshes fee in the next window`() = runTest {
        startFeeLoading()
        quoteState.value = loadedQuote()
        runCurrent()
        advanceTimeBy(2_000)
        quoteState.value = loadedQuote()
        runCurrent()
        advanceTimeBy(12_000)
        runCurrent()

        assertEquals(listOf(300L, 10_300L), startedAt)
        assertEquals(2, completedFees.size)
    }

    @Test
    fun `user input bypasses interval and resets the next background deadline`() = runTest {
        startFeeLoading()
        quoteState.value = loadedQuote()
        runCurrent()
        advanceTimeBy(2_000)
        quoteState.value = loadedQuote(output = 2_000)
        runCurrent()
        advanceTimeBy(2_000)
        quoteState.value = loadedQuote(output = 3_000, origin = QuoteRefreshOrigin.USER_INPUT)
        runCurrent()
        advanceTimeBy(2_000)
        quoteState.value = loadedQuote(output = 4_000)
        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()

        assertEquals(listOf(300L, 4_300L, 14_300L), startedAt)
    }

    @Test
    fun `market quote arriving during input debounce cannot delay changed amount fee`() = runTest {
        startFeeLoading()
        quoteState.value = loadedQuote()
        runCurrent()
        advanceTimeBy(4_000)
        val changedSettings = settings.copy(amount = BigInteger.valueOf(200))
        quoteState.value = loadedQuote(origin = QuoteRefreshOrigin.USER_INPUT, quoteSettings = changedSettings)
        runCurrent()
        advanceTimeBy(100)
        quoteState.value = loadedQuote(output = 2_000, quoteSettings = changedSettings)
        runCurrent()
        advanceTimeBy(301)

        assertEquals(listOf(300L, 4_400L), startedAt)
    }

    @Test
    fun `changed inputs bypass interval even when state flow conflates user quote`() = runTest {
        startFeeLoading()
        quoteState.value = loadedQuote()
        runCurrent()
        advanceTimeBy(4_000)
        val changedSettings = settings.copy(slippage = 1.percents)
        quoteState.value = loadedQuote(origin = QuoteRefreshOrigin.USER_INPUT, quoteSettings = changedSettings)
        quoteState.value = loadedQuote(output = 2_000, quoteSettings = changedSettings)
        runCurrent()
        advanceTimeBy(301)

        assertEquals(listOf(300L, 4_300L), startedAt)
    }

    @Test
    fun `loading cancels queued background fee while new user quote is pending`() = runTest {
        startFeeLoading()
        quoteState.value = loadedQuote()
        runCurrent()
        advanceTimeBy(2_000)
        quoteState.value = loadedQuote(output = 2_000)
        runCurrent()
        advanceTimeBy(2_000)
        quoteState.value = QuotingState.Loading
        runCurrent()
        advanceTimeBy(8_000)
        runCurrent()
        assertEquals(listOf(300L), startedAt)

        quoteState.value = loadedQuote(origin = QuoteRefreshOrigin.USER_INPUT)
        runCurrent()
        advanceTimeBy(301)
        assertEquals(listOf(300L, 12_300L), startedAt)
    }

    @Test
    fun `clearing form cancels queued fee refresh`() = runTest {
        startFeeLoading()
        quoteState.value = loadedQuote()
        runCurrent()
        advanceTimeBy(2_000)
        quoteState.value = loadedQuote(output = 2_000)
        runCurrent()
        advanceTimeBy(2_000)
        quoteState.value = QuotingState.Default
        runCurrent()
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(listOf(300L), startedAt)
    }

    @Test
    fun `leaving screen cancels queued fee refresh`() = runTest {
        val job = startFeeLoading()
        quoteState.value = loadedQuote()
        runCurrent()
        advanceTimeBy(2_000)
        quoteState.value = loadedQuote(output = 2_000)
        runCurrent()
        job.cancel()
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(listOf(300L), startedAt)
    }

    @Test
    fun `fee is invalid after changing amount tokens direction slippage or wallet`() {
        val snapshot = SwapFeeSnapshot(loadedQuote(), swapFee)
        val changedSettings = listOf(
            settings.copy(amount = BigInteger.valueOf(200)),
            settings.copy(assetIn = assetOut),
            settings.copy(assetOut = assetIn),
            settings.copy(swapDirection = SwapDirection.SPECIFIED_OUT),
            settings.copy(slippage = 1.percents),
        )

        changedSettings.forEach { assertFalse(snapshot.matchesInputs(it, metaAccountId = 1)) }
        assertFalse(snapshot.matchesInputs(settings, metaAccountId = 2))
    }

    @Test
    fun `confirmation preserves the quote used for fee estimation after market updates`() {
        val estimatedQuote = loadedQuote()
        val snapshot = SwapFeeSnapshot(estimatedQuote, swapFee)
        quoteState.value = loadedQuote(output = 2_000)

        val payload = snapshot.toValidationPayload()

        assertSame(estimatedQuote.quote, payload.swapQuote)
        assertSame(swapFee, payload.fee)
        assertEquals(settings.slippage, payload.slippage)
        assertEquals(1L, payload.metaAccountId)
    }

    private fun TestScope.startFeeLoading(): Job {
        var feeJob: Job? = null
        return quoteState.throttleFeeRefreshes(testScheduler.timeSource)
            .onEach { quote ->
                startedAt += testScheduler.currentTime
                feeJob?.cancel()
                feeJob = backgroundScope.launch {
                    delay(3_000)
                    val snapshot = SwapFeeSnapshot(quote, swapFee)
                    if (snapshot.matchesInputs(settings, metaAccountId = 1)) completedFees += snapshot
                }
            }
            .launchIn(backgroundScope)
    }

    private fun loadedQuote(
        output: Long = 1_000,
        origin: QuoteRefreshOrigin = QuoteRefreshOrigin.SUBSCRIPTION,
        quoteSettings: SwapSettings = settings,
        route: List<SwapGraphEdge> = listOf(edge),
    ): QuotingState.Loaded {
        val amountIn = requireNotNull(quoteSettings.amount)
        val amountOut = BigInteger.valueOf(output)
        val direction = requireNotNull(quoteSettings.swapDirection)
        val path = QuotedPath(direction, route.map { QuotedEdge(amountIn, amountOut, it) }, PathRoughFeeEstimation.zero(), netAmountOut = amountOut)
        val quote = SwapQuote(
            amountIn = ChainAssetWithAmount(assetIn, amountIn),
            amountOut = ChainAssetWithAmount(assetOut, amountOut),
            priceImpact = Fraction.ZERO,
            quotedPath = path,
            executionEstimate = SwapExecutionEstimate(emptyList(), Duration.ZERO),
            direction = direction,
            requestedAmount = amountIn,
        )
        val args = SwapQuoteArgs(token, token, amountIn, direction, metaAccountId = 1)
        return QuotingState.Loaded(quote, args, origin, quoteSettings)
    }
}
