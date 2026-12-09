package io.novafoundation.nova.feature_swap_impl.presentation.main

import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.common.utils.Fraction.Companion.percents
import io.novafoundation.nova.common.view.ButtonState
import io.novafoundation.nova.feature_swap_impl.data.SwapTermsPreferences
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA.ExchangerAAssetExchange
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrderState
import io.novafoundation.nova.feature_swap_impl.domain.swap.QuoteProviderException
import io.novafoundation.nova.feature_swap_impl.presentation.confirmation.SwapConfirmationAction
import io.novafoundation.nova.feature_swap_impl.presentation.confirmation.hasExecution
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Before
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

    @Before
    fun setupRoute() {
        `when`(edge.from).thenReturn(FullChainAssetId("a", 0))
        `when`(edge.to).thenReturn(FullChainAssetId("b", 0))
        `when`(edge.exchangeId).thenReturn("on-chain")
    }

    @Test
    fun `execution opens only once review has a signed deposit outcome`() {
        val beforeSigning = listOf(
            ExternalSwapOrderState.NotStarted,
            ExternalSwapOrderState.CreationPending,
            ExternalSwapOrderState.Created,
            ExternalSwapOrderState.OutsideSwapLimits(java.math.BigDecimal.ONE, java.math.BigDecimal.TEN),
            ExternalSwapOrderState.DepositBlocked,
            ExternalSwapOrderState.DepositSigning,
        )
        assertTrue(beforeSigning.none { it.hasExecution() })
        val signed = listOf(ExternalSwapOrderState.DepositSubmitted, ExternalSwapOrderState.DepositSubmissionUnknown, ExternalSwapOrderState.DepositRejected)
        assertTrue(signed.all { it.hasExecution() })
    }

    @Test
    fun `provider quote replaces pending on-chain fee estimation`() = runTest {
        startFeeLoading()
        quoteState.value = loadedQuote()
        runCurrent()
        advanceTimeBy(100)
        val deposit = mock(SwapGraphEdge::class.java)
        val mixed = loadedQuote(route = listOf(edge, deposit))
        quoteState.value = mixed
        advanceTimeBy(4_000)
        runCurrent()
        assertEquals(listOf(400L), startedAt)
        assertSame(mixed, completedFees.single().quote)
    }

    @Test
    fun `quote loading preserves details layout and repeated quotes do not emit layout changes`() = runTest {
        val external = mock(SwapGraphEdge::class.java)
        val states = flowOf(
            QuotingState.Loading,
            QuotingState.Default,
            loadedQuote(),
            QuotingState.Loading,
            loadedQuote(output = 2_000),
            loadedQuote(route = listOf(external)),
            QuotingState.Loading,
            loadedQuote(output = 3_000, route = listOf(external)),
            QuotingState.PayLimit(QuoteProviderException.DepositLimit.BelowMinimum(assetIn, BigInteger.TEN)),
            QuotingState.Error(IllegalStateException("Quote unavailable")),
        )

        assertEquals(
            listOf(SwapFormDetails.HIDDEN, SwapFormDetails.ON_CHAIN, SwapFormDetails.EXTERNAL, SwapFormDetails.HIDDEN),
            states.formDetails().toList()
        )
    }

    @Test
    fun `quote or fee not loaded prevents review even when an earlier fee exists`() {
        val quote = loadedQuote()
        val snapshot = feeSnapshotFor(quote)
        val pendingQuotes = listOf(
            QuotingState.Default,
            QuotingState.Loading,
            QuotingState.PayLimit(QuoteProviderException.DepositLimit.BelowMinimum(assetIn, BigInteger.TEN)),
            QuotingState.Error(IllegalStateException("Quote unavailable")),
        )
        for (state in pendingQuotes) {
            assertSame(SwapFeeSnapshotState.NotReady, currentSwapFeeSnapshot(state, snapshot, settings, 1, feeLoaded = true))
        }
        assertSame(SwapFeeSnapshotState.NotReady, currentSwapFeeSnapshot(quote, null, settings, 1, feeLoaded = true))
        assertSame(SwapFeeSnapshotState.NotReady, currentSwapFeeSnapshot(quote, snapshot, settings, 1, feeLoaded = false))
    }

    @Test
    fun `changed settings wallet or route make an otherwise loaded fee stale`() {
        val quote = loadedQuote()
        val snapshot = feeSnapshotFor(quote)
        val changedSettings = settings.copy(amount = BigInteger.valueOf(200))
        val external = mock(SwapGraphEdge::class.java)
        val directEdge = edge.routeId()
        `when`(external.from).thenReturn(directEdge.from)
        `when`(external.to).thenReturn(directEdge.to)
        `when`(external.exchangeId).thenReturn("external")

        assertSame(SwapFeeSnapshotState.Stale, currentSwapFeeSnapshot(quote, snapshot, changedSettings, 1, feeLoaded = true))
        assertSame(SwapFeeSnapshotState.Stale, currentSwapFeeSnapshot(quote, snapshot, settings, 2, feeLoaded = true))
        val unownedQuote = quote.copy(quoteArgs = quote.quoteArgs.copy(metaAccountId = null))
        val unownedSnapshot = SwapFeeSnapshot(unownedQuote, swapFee)
        assertSame(SwapFeeSnapshotState.Stale, currentSwapFeeSnapshot(unownedQuote, unownedSnapshot, settings, 1, feeLoaded = true))
        assertSame(
            SwapFeeSnapshotState.Stale,
            currentSwapFeeSnapshot(loadedQuote(route = listOf(external)), snapshot, settings, 1, feeLoaded = true)
        )
    }

    @Test
    fun `ready fee carries verified wallet and preserves estimated quote through a market refresh`() {
        val quote = loadedQuote()
        val snapshot = feeSnapshotFor(quote)
        val state = currentSwapFeeSnapshot(loadedQuote(output = 2_000), snapshot, settings, 1, feeLoaded = true)

        assertTrue(state is SwapFeeSnapshotState.Ready)
        val ready = state as SwapFeeSnapshotState.Ready
        val payload = ready.payload
        assertSame(quote.quote, payload.swapQuote)
        assertSame(swapFee, payload.fee)
        assertEquals(1L, payload.metaAccountId)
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
            val reviewed = snapshot.toSwapPayload(metaAccountId = 1)
            assertSame(quote.quote, reviewed.swapQuote)
            assertSame(swapFee, reviewed.fee)
        }
    }

    @Test
    fun `direct ChangeNOW route shows terms until the user agrees`() {
        val preferences = mock(SwapTermsPreferences::class.java)
        val external = mock(SwapGraphEdge::class.java)
        `when`(external.exchangeId).thenReturn(ExchangerAAssetExchange.EXCHANGE_ID)
        val direct = loadedQuote(route = listOf(external)).quote
        val firstVisit = direct.confirmationAction(agreedForReview = false, preferences = preferences)
        assertEquals(SwapConfirmationAction.SHOW_TERMS, firstVisit)
        assertEquals(ButtonState.NORMAL, firstVisit.buttonState(loading = false, busy = false, order = ExternalSwapOrderState.NotStarted))
        assertEquals(SwapConfirmationAction.SUBMIT_DEPOSIT, direct.confirmationAction(agreedForReview = true, preferences = preferences))
        assertEquals(SwapConfirmationAction.SHOW_TERMS, direct.confirmationAction(agreedForReview = false, preferences = preferences))

        `when`(preferences.isAccepted(ExchangerAAssetExchange.EXCHANGE_ID)).thenReturn(true)
        assertEquals(SwapConfirmationAction.SUBMIT_DEPOSIT, direct.confirmationAction(agreedForReview = false, preferences = preferences))
        verify(preferences, never()).markAccepted(anyString())
    }

    @Test
    fun `region refusal disables direct exchange both before and after agreement`() {
        val preferences = mock(SwapTermsPreferences::class.java)
        val external = mock(SwapGraphEdge::class.java)
        `when`(external.exchangeId).thenReturn(ExchangerAAssetExchange.EXCHANGE_ID)
        val quote = loadedQuote(route = listOf(external)).quote

        for (agreed in listOf(false, true)) {
            assertEquals(SwapConfirmationAction.UNAVAILABLE, quote.confirmationAction(agreed, preferences, regionUnavailable = true))
        }
        verify(preferences, never()).isAccepted(anyString())
    }

    @Test
    fun `mixed ChangeNOW route disables confirm before checking terms`() {
        val preferences = mock(SwapTermsPreferences::class.java)
        val external = mock(SwapGraphEdge::class.java)
        `when`(external.exchangeId).thenReturn(ExchangerAAssetExchange.EXCHANGE_ID)

        for (route in listOf(listOf(edge, external), listOf(external, edge))) {
            val quote = loadedQuote(route = route).quote
            val action = quote.confirmationAction(agreedForReview = false, preferences = preferences)
            assertEquals(SwapConfirmationAction.UNAVAILABLE, action)
            assertEquals(ButtonState.DISABLED, action.buttonState(loading = false, busy = false, order = ExternalSwapOrderState.NotStarted))
            assertEquals(SwapConfirmationAction.UNAVAILABLE, quote.confirmationAction(agreedForReview = true, preferences = preferences))
        }
        verify(preferences, never()).isAccepted(anyString())
    }

    @Test
    fun `on-chain confirms directly and other external providers cannot execute`() {
        val preferences = mock(SwapTermsPreferences::class.java)
        val otherProvider = mock(SwapGraphEdge::class.java)
        `when`(otherProvider.exchangeId).thenReturn("other-provider")

        val onChain = loadedQuote().quote.confirmationAction(agreedForReview = false, preferences = preferences)
        assertEquals(SwapConfirmationAction.EXECUTE, onChain)
        assertEquals(ButtonState.NORMAL, onChain.buttonState(loading = false, busy = false, order = ExternalSwapOrderState.NotStarted))
        val other = loadedQuote(route = listOf(otherProvider)).quote.confirmationAction(agreedForReview = false, preferences = preferences)
        assertEquals(SwapConfirmationAction.UNAVAILABLE, other)
        verify(preferences, never()).markAccepted(anyString())
    }

    @Test
    fun `loading or validation in progress prevents showing terms or starting execution`() {
        for (action in listOf(SwapConfirmationAction.SHOW_TERMS, SwapConfirmationAction.SUBMIT_DEPOSIT, SwapConfirmationAction.EXECUTE)) {
            assertEquals(ButtonState.DISABLED, action.buttonState(loading = true, busy = false, order = ExternalSwapOrderState.NotStarted))
            assertEquals(ButtonState.PROGRESS, action.buttonState(loading = false, busy = true, order = ExternalSwapOrderState.NotStarted))
        }
    }

    @Test
    fun `direct confirm can resume an unfunded order but cannot repeat a deposit`() {
        val action = SwapConfirmationAction.SUBMIT_DEPOSIT
        assertEquals(ButtonState.NORMAL, action.buttonState(loading = false, busy = false, order = ExternalSwapOrderState.NotStarted))

        assertEquals(ButtonState.PROGRESS, action.buttonState(loading = false, busy = true, order = ExternalSwapOrderState.CreationPending))
        assertEquals(ButtonState.NORMAL, action.buttonState(loading = false, busy = false, order = ExternalSwapOrderState.CreationPending))

        assertEquals(ButtonState.NORMAL, action.buttonState(loading = false, busy = false, order = ExternalSwapOrderState.Created))

        val unavailableOrders = listOf(
            ExternalSwapOrderState.DepositSigning,
            ExternalSwapOrderState.DepositSubmissionUnknown,
            ExternalSwapOrderState.DepositSubmitted,
            ExternalSwapOrderState.DepositRejected,
            ExternalSwapOrderState.DepositBlocked,
            ExternalSwapOrderState.OutsideSwapLimits(payAmount = "20".toBigDecimal(), receiveAmount = "0.15".toBigDecimal())
        )
        for (order in unavailableOrders) {
            assertEquals(ButtonState.DISABLED, action.buttonState(loading = false, busy = false, order = order))
            assertEquals(ButtonState.DISABLED, SwapConfirmationAction.SHOW_TERMS.buttonState(loading = false, busy = false, order = order))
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

        val payload = snapshot.toSwapPayload(metaAccountId = 1)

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

    private fun feeSnapshotFor(quote: QuotingState.Loaded): SwapFeeSnapshot {
        val route = quote.quote.quotedPath.path.map { it.edge.routeId() }
        `when`(swapFee.route).thenReturn(route)
        return SwapFeeSnapshot(quote, swapFee)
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
