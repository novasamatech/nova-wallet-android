package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue.ExchangerASwapPair
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.common.data.storage.DebugSettings
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.test_shared.whenever
import com.google.gson.Gson
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAQuoteArgs
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAAmountConstraints
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAQuoteResult
import io.novafoundation.nova.feature_wallet_api.domain.model.planksFromAmount
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.any
import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import kotlin.time.Duration.Companion.minutes

class ExchangerAQuoteRepositoryTest {

    private val gson = Gson()

    private val assetIn = asset("asset-hub", 1, 6)

    private val assetOut = asset("bittensor", 0, 9)

    private val source = mock(ExchangerASource::class.java)

    private val amountConstraints = ExchangerAAmountConstraints()

    private val debugSettings = mock(DebugSettings::class.java).also {
        whenever(it.changeNowSimulation()).thenReturn(ChangeNowSimulation.DISABLED)
    }

    private val repository = ExchangerAQuoteRepository(source = source, amountConstraints = amountConstraints, debugSettings = debugSettings)

    @Test
    fun `Exchanger A digit limits respect both asset and provider precision`() {
        assertEquals(6, amountConstraints.forAsset(assetIn).maxFractionDigits)
        assertEquals(8, amountConstraints.forAsset(assetOut).maxFractionDigits)
        assertEquals(15, amountConstraints.forAsset(assetOut).maxIntegerDigits)
    }

    @Test
    fun `quote retains the scenario sent even if the debug setting changes in flight`() = runBlocking {
        whenever(debugSettings.changeNowSimulation()).thenReturn(ChangeNowSimulation.REFUNDED)
        whenever(source.quote(any(), eq(ChangeNowSimulation.REFUNDED))).thenAnswer {
            whenever(debugSettings.changeNowSimulation()).thenReturn(ChangeNowSimulation.DISABLED)
            remote()
        }

        val quote = repository.quote(args()) as ExchangerAQuoteResult.Quote

        assertEquals(ChangeNowSimulation.REFUNDED, quote.simulation)
    }

    @Test
    fun `both quote directions send catalogue IDs and price network fees in local assets`() = runBlocking {
        val pair = ExchangerASwapPair(assetIn = assetIn, assetOut = assetOut, remoteAssetInId = 31, remoteAssetOutId = 47)
        for (direction in SwapDirection.values()) {
            val args = args(direction = direction).copy(pair = pair)
            val request = mapExchangerAQuoteRequest(args, amountConstraints)
            assertEquals(31, request.from.assetId)
            assertEquals(47, request.to.assetId)
            val quote = mapExchangerAQuote(remote(), args) as ExchangerAQuoteResult.Quote
            assertSame(assetIn, quote.depositFee?.chainAsset)
            assertSame(assetOut, quote.withdrawalFee?.chainAsset)
        }
    }

    @Test
    fun `quote maps amounts fees and identity without deducting provider fees again`() = runBlocking {
        val args = args()
        `when`(source.quote(any(), eq(ChangeNowSimulation.DISABLED))).thenReturn(remote())

        val result = repository.quote(args) as ExchangerAQuoteResult.Quote

        assertSame(args, result.args)
        assertSame(assetIn, result.amountIn.chainAsset)
        assertSame(assetOut, result.amountOut.chainAsset)
        assertEquals(BigInteger("100000000"), result.amountIn.amount)
        assertEquals(BigInteger("42113900"), result.amountOut.amount)
        assertSame(assetIn, result.depositFee?.chainAsset)
        assertEquals(BigDecimal("0.0017"), result.depositFee?.decimalAmount)
        assertSame(assetOut, result.withdrawalFee?.chainAsset)
        assertEquals(BigDecimal("0.00006"), result.withdrawalFee?.decimalAmount)
        assertEquals(10.minutes..60.minutes, result.executionTime)
        assertEquals(BigInteger("1000000"), result.limits.min)
        assertNull(result.limits.max)
    }

    @Test
    fun `receive quote retains the backend estimate even when it differs from requested output`() = runBlocking {
        val args = args(amount = "0.04", direction = SwapDirection.SPECIFIED_OUT)
        var sent: ExchangerAQuoteRequest? = null
        `when`(source.quote(any(), eq(ChangeNowSimulation.DISABLED))).thenAnswer {
            sent = it.getArgument(0)
            remote()
        }

        val result = repository.quote(args) as ExchangerAQuoteResult.Quote

        assertNull(sent?.payAmount)
        assertEquals("0.04", sent?.receiveAmount)
        assertEquals(BigInteger("40000000"), result.args.amount)
        assertEquals(BigInteger("42113900"), result.amountOut.amount)
    }

    @Test
    fun `request uses asset identifiers and exact plain token units`() {
        val request = mapExchangerAQuoteRequest(args(amount = "100.000001"), amountConstraints)

        assertEquals(assetIn.chainId, request.from.chainId)
        assertEquals(assetIn.id, request.from.assetId)
        assertEquals(assetOut.chainId, request.to.chainId)
        assertEquals("100.000001", request.payAmount)
        assertNull(request.receiveAmount)
    }

    @Test
    fun `eight decimal receive request is accepted without exponent notation`() {
        val request = mapExchangerAQuoteRequest(args("0.00000001", SwapDirection.SPECIFIED_OUT), amountConstraints)

        assertEquals("0.00000001", request.receiveAmount)
    }

    @Test
    fun `too precise nonpositive and overflowing amounts fail before requesting a quote`() = runBlocking {
        val invalid = listOf(
            args("0"),
            args("-1"),
            args("1000000000000000"),
            args("0.000000001", SwapDirection.SPECIFIED_OUT)
        )
        for (args in invalid) {
            assertTrue(runCatching { repository.quote(args) }.exceptionOrNull() is IllegalArgumentException)
        }
        verifyNoInteractions(source)
    }

    @Test
    fun `fifteen integer digits are accepted including amounts with stripped trailing zeros`() {
        for (amount in listOf("999999999999999.999999", "100000000000000")) {
            val request = mapExchangerAQuoteRequest(args(amount), amountConstraints)

            assertEquals(amount, request.payAmount)
        }
    }

    @Test
    fun `same asset request is rejected before HTTP`() = runBlocking {
        val args = args().let { it.copy(pair = it.pair.copy(assetOut = it.pair.assetIn)) }

        assertTrue(runCatching { repository.quote(args) }.exceptionOrNull() is IllegalArgumentException)
        verifyNoInteractions(source)
    }

    @Test
    fun `null and zero fees remain distinct`() {
        val json = QUOTE.replace("\"0.0017\"", "null").replace("\"0.00006\"", "\"0\"")
            .replace("""{"min":10,"max":60}""", "null")
        val result = mapExchangerAQuote(remote(json), args()) as ExchangerAQuoteResult.Quote

        assertNull(result.depositFee)
        assertEquals(BigDecimal.ZERO, result.withdrawalFee?.decimalAmount)
        assertNull(result.executionTime)
    }

    @Test
    fun `limit responses map both reasons with unbounded maximum allowed`() {
        val reasons = mapOf(
            "below_minimum" to ExchangerAQuoteResult.OutOfRange.Reason.BELOW_MINIMUM,
            "above_maximum" to ExchangerAQuoteResult.OutOfRange.Reason.ABOVE_MAXIMUM
        )
        for ((remoteReason, expectedReason) in reasons) {
            val json = """{"kind":"out_of_range","reason":"$remoteReason","limits":{"minPayAmount":"1","maxPayAmount":null}}"""
            val result = mapExchangerAQuote(remote(json), args()) as ExchangerAQuoteResult.OutOfRange
            assertEquals(expectedReason, result.reason)
            assertNull(result.limits.max)
        }
    }

    @Test
    fun `pay quote cannot silently change the requested payment`() {
        assertInvalid(QUOTE.replace("\"payAmount\":\"100\"", "\"payAmount\":\"101\""))
    }

    @Test
    fun `exact lower and upper payment limits are accepted`() {
        val json = QUOTE.replace("\"minPayAmount\":\"1\"", "\"minPayAmount\":\"100\"")
            .replace("\"maxPayAmount\":null", "\"maxPayAmount\":\"100\"")

        val result = mapExchangerAQuote(remote(json), args()) as ExchangerAQuoteResult.Quote

        assertEquals(result.amountIn.amount, result.limits.min)
        assertEquals(result.amountIn.amount, result.limits.max)
    }

    @Test
    fun `inverted limits and quoted payment outside limits are rejected`() {
        assertInvalid(
            QUOTE.replace("\"maxPayAmount\":null", "\"maxPayAmount\":\"0.5\""),
            QUOTE.replace("\"maxPayAmount\":null", "\"maxPayAmount\":\"99\""),
            QUOTE.replace("\"minPayAmount\":\"1\"", "\"minPayAmount\":\"101\"")
        )
    }

    @Test
    fun `equivalent decimal responses produce the same balance`() {
        for (value in listOf("1000", "1e3", "01000.0000000000")) {
            val response = remote(QUOTE.replace("0.0421139", value))
            val result = mapExchangerAQuote(response, args()) as ExchangerAQuoteResult.Quote
            assertEquals(BigInteger("1000000000000"), result.amountOut.amount)
        }
    }

    @Test
    fun `response amounts have no provider digit cap and use the asset precision`() {
        val highPrecisionAsset = asset("test", 0, precision = 37)
        assertEquals(BigInteger.TEN.pow(24), parseExchangerAAmount("1e15", assetOut, "receiveAmount", allowZero = false))
        assertEquals(BigInteger.ONE, parseExchangerAAmount("1e-37", highPrecisionAsset, "receiveAmount", allowZero = false))
    }

    @Test
    fun `malformed nonpositive and over precise output amounts are rejected`() {
        for (invalid in listOf("0", "-1", "NaN", " 1", "0.0000000001")) {
            assertInvalid(QUOTE.replace("0.0421139", invalid))
        }
    }

    @Test
    fun `unknown response kind or limit reason cannot become a usable quote`() {
        assertInvalid(
            QUOTE.replace("\"kind\":\"quote\"", "\"kind\":\"future_kind\""),
            """{"kind":"out_of_range","reason":"future_reason","limits":{"minPayAmount":"1","maxPayAmount":null}}"""
        )
    }

    @Test
    fun `missing required response fields and partial duration are rejected`() {
        assertInvalid(
            "{}",
            QUOTE.replace("\"payAmount\":\"100\",", ""),
            QUOTE.replace("\"receiveAmount\":\"0.0421139\",", ""),
            QUOTE.replace("""{"minPayAmount":"1","maxPayAmount":null}""", "null"),
            QUOTE.replace("""{"deposit":"0.0017","withdrawal":"0.00006"}""", "null"),
            QUOTE.replace("""{"min":10,"max":60}""", """{"min":10}""")
        )
    }

    @Test
    fun `provider fees can contain fractions of the smallest token unit in both directions`() {
        val json = QUOTE.replace("0.0017", "0.0000001").replace("0.00006", "0.000000000123456789")
        for (direction in SwapDirection.values()) {
            val quote = mapExchangerAQuote(remote(json), args(direction = direction)) as ExchangerAQuoteResult.Quote

            assertEquals(BigDecimal("0.0000001"), quote.depositFee?.decimalAmount)
            assertEquals(BigDecimal("0.000000000123456789"), quote.withdrawalFee?.decimalAmount)
            assertEquals(BigInteger("100000000"), quote.amountIn.amount)
            assertEquals(BigInteger("42113900"), quote.amountOut.amount)
        }
    }

    @Test
    fun `fractional pay limits keep the exact USDT quote in both directions`() = runBlocking {
        val json = QUOTE.replace("\"payAmount\":\"100\"", "\"payAmount\":\"19.5\"")
            .replace("\"minPayAmount\":\"1\"", "\"minPayAmount\":\"0.2877999\"")
            .replace("\"maxPayAmount\":null", "\"maxPayAmount\":\"19.5000001\"")
        whenever(source.quote(any(), eq(ChangeNowSimulation.DISABLED))).thenReturn(remote(json))
        val pair = ExchangerASwapPair(
            assetIn = asset("eip155:1", 1, 6),
            assetOut = asset("polkadot", 0, 10),
            remoteAssetInId = 31,
            remoteAssetOutId = 0,
        )

        for (direction in SwapDirection.values()) {
            val amount = when (direction) {
                SwapDirection.SPECIFIED_IN -> BigInteger("19500000")
                SwapDirection.SPECIFIED_OUT -> BigInteger("421139000")
            }
            val request = ExchangerAQuoteArgs(pair = pair, amount = amount, swapDirection = direction)
            val quote = repository.quote(request) as ExchangerAQuoteResult.Quote

            assertEquals(BigInteger("287800"), quote.limits.min)
            assertEquals(BigInteger("19500000"), quote.limits.max)
            assertEquals(BigInteger("19500000"), quote.amountIn.amount)
            assertEquals(BigInteger("421139000"), quote.amountOut.amount)
        }
    }

    @Test
    fun `out of range reports the first payable unit even for a subunit minimum`() {
        val json = """{"kind":"out_of_range","reason":"below_minimum","limits":{"minPayAmount":"0.0000001","maxPayAmount":null}}"""

        val result = mapExchangerAQuote(remote(json), args(direction = SwapDirection.SPECIFIED_OUT)) as ExchangerAQuoteResult.OutOfRange

        assertEquals(BigInteger.ONE, result.limits.min)
        assertNull(result.limits.max)
    }

    @Test
    fun `rounding limits never widens the allowed range or changes a payment`() {
        assertInvalid(
            QUOTE.replace("\"minPayAmount\":\"1\"", "\"minPayAmount\":\"100.0000001\""),
            QUOTE.replace("\"maxPayAmount\":null", "\"maxPayAmount\":\"99.9999999\""),
            QUOTE.replace("\"payAmount\":\"100\"", "\"payAmount\":\"100.0000001\""),
            QUOTE.replace("\"minPayAmount\":\"1\"", "\"minPayAmount\":\"0\""),
            QUOTE.replace("\"maxPayAmount\":null", "\"maxPayAmount\":\"NaN\""),
            """{"kind":"out_of_range","reason":"below_minimum","limits":{"minPayAmount":"1.0000001","maxPayAmount":"1.0000009"}}""",
        )
    }

    @Test
    fun `invalid fees and time ranges are rejected`() {
        assertInvalid(
            QUOTE.replace("0.0017", "-1"),
            QUOTE.replace("0.0017", "NaN"),
            QUOTE.replace("0.00006", "-0.0000000001"),
            QUOTE.replace("0.00006", ""),
            QUOTE.replace("""{"min":10,"max":60}""", """{"min":-1,"max":60}"""),
            QUOTE.replace("""{"min":10,"max":60}""", """{"min":60,"max":10}""")
        )
    }

    @Test
    fun `transport errors and cancellation propagate from repository`() = runBlocking {
        for (expected in listOf(IOException("Unavailable"), CancellationException("Cancelled"))) {
            doAnswer { throw expected }.`when`(source).quote(any(), eq(ChangeNowSimulation.DISABLED))

            assertSame(expected, runCatching { repository.quote(args()) }.exceptionOrNull())
        }
    }

    private fun assertInvalid(vararg responses: String) {
        for (json in responses) {
            val error = runCatching { mapExchangerAQuote(remote(json), args()) }.exceptionOrNull()
            assertTrue("Expected invalid quote error, got $error", error is IOException)
        }
    }

    private fun remote(json: String = QUOTE): ExchangerAQuoteRemote = gson.fromJson(json, ExchangerAQuoteRemote::class.java)

    private fun args(amount: String = "100", direction: SwapDirection = SwapDirection.SPECIFIED_IN): ExchangerAQuoteArgs {
        val specifiedAsset = if (direction == SwapDirection.SPECIFIED_IN) assetIn else assetOut
        return ExchangerAQuoteArgs(
            pair = ExchangerASwapPair(assetIn = assetIn, assetOut = assetOut, remoteAssetInId = assetIn.id, remoteAssetOutId = assetOut.id),
            amount = specifiedAsset.planksFromAmount(amount.toBigDecimal()),
            swapDirection = direction
        )
    }

    private fun asset(chainId: String, id: Int, precision: Int) = Chain.Asset(
        icon = null,
        id = id,
        priceId = null,
        chainId = chainId,
        symbol = TokenSymbol(chainId),
        precision = precision.asPrecision(),
        buyProviders = emptyMap(),
        sellProviders = emptyMap(),
        staking = emptyList(),
        type = Chain.Asset.Type.Native,
        source = Chain.Asset.Source.DEFAULT,
        name = chainId
    )

    companion object {

        private val QUOTE = """
            {"kind":"quote","payAmount":"100","receiveAmount":"0.0421139",
             "limits":{"minPayAmount":"1","maxPayAmount":null},
             "networkFees":{"deposit":"0.0017","withdrawal":"0.00006"},
             "durationMinutes":{"min":10,"max":60},"warning":null}
        """.trimIndent()
    }
}
