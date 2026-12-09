package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.common.data.network.NetworkApiCreator
import io.novafoundation.nova.infrastructure.InfrastructureUrlMissingException
import io.novafoundation.nova.infrastructure.InfrastructureUrls
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException

class ExchangerASourceTest {

    private val payAsset = ExchangerAAssetReference("asset-hub", 1)

    private val receiveAsset = ExchangerAAssetReference("bittensor", 0)

    @Test
    fun `assets preserve backend direction flags and use the configured origin`() = runBlocking {
        val fixture = Fixture(
            """{"assets":[{"chainId":"asset-hub","assetId":1,"send":true,"receive":false}]}"""
        )

        val result = fixture.source.assets()

        assertEquals("asset-hub", result.single().chainId)
        assertEquals(1, result.single().assetId)
        assertEquals(true, result.single().send)
        assertEquals(false, result.single().receive)
        val request = fixture.backend.requests.single()
        assertEquals("GET", request.method)
        assertEquals("https://infra.test/v1/exchanger-a/assets", request.url.toString())
    }

    @Test
    fun `empty assets is a successful empty catalogue`() = runBlocking {
        val fixture = Fixture("""{"assets":[]}""")

        assertTrue(fixture.source.assets().isEmpty())
    }

    @Test
    fun `null entries are filtered while valid assets are preserved`() = runBlocking {
        val fixture = Fixture(
            """{"assets":[null,{"chainId":"asset-hub","assetId":1,"send":true,"receive":false},null]}"""
        )

        val assets = fixture.source.assets()

        assertEquals(1, assets.size)
        assertEquals("asset-hub", assets.single().chainId)
        assertEquals(1, assets.single().assetId)
    }

    @Test
    fun `missing assets field is an error rather than an empty catalogue`() = runBlocking {
        for (json in listOf("{}", """{"assets":null}""")) {
            val fixture = Fixture(json)

            assertTrue(runCatching { fixture.source.assets() }.exceptionOrNull() is IOException)
        }
    }

    @Test
    fun `pay quote sends only pay amount as a decimal string`() = runBlocking {
        val fixture = Fixture(QUOTE)
        val request = ExchangerAQuoteRequest.pay(payAsset, receiveAsset, "100.000001")

        val result = fixture.source.quote(request)

        val sent = fixture.backend.requests.single()
        assertEquals("POST", sent.method)
        assertEquals("https://infra.test/v1/exchanger-a/quotes", sent.url.toString())
        assertFalse(sent.body!!.isOneShot())
        assertEquals(
            """{"from":{"chainId":"asset-hub","assetId":1},"to":{"chainId":"bittensor","assetId":0},"payAmount":"100.000001"}""",
            sent.bodyText()
        )
        assertEquals("quote", result.kind)
        assertEquals("100.000001", result.payAmount)
        assertEquals("0.0421139", result.receiveAmount)
        assertEquals("0.2877999", result.limits.minPayAmount)
        assertNull(result.limits.maxPayAmount)
        assertEquals("0.0017", result.networkFees?.deposit)
        assertEquals("0.00006", result.networkFees?.withdrawal)
        assertEquals(10, result.durationMinutes?.min)
        assertEquals(60, result.durationMinutes?.max)
    }

    @Test
    fun `receive quote sends only receive amount and retains the returned estimate`() = runBlocking {
        val fixture = Fixture(QUOTE)
        val request = ExchangerAQuoteRequest.receive(payAsset, receiveAsset, "0.042")

        val result = fixture.source.quote(request)

        assertEquals(
            """{"from":{"chainId":"asset-hub","assetId":1},"to":{"chainId":"bittensor","assetId":0},"receiveAmount":"0.042"}""",
            fixture.backend.requests.single().bodyText()
        )
        assertEquals("100.000001", result.payAmount)
        assertEquals("0.0421139", result.receiveAmount)
    }

    @Test
    fun `out of range retains both limits and does not fabricate quote amounts`() = runBlocking {
        val fixture = Fixture(
            """{"kind":"out_of_range","reason":"above_maximum","limits":{"minPayAmount":"1","maxPayAmount":"500"}}"""
        )
        val request = ExchangerAQuoteRequest.pay(payAsset, receiveAsset, "600")

        val result = fixture.source.quote(request)

        assertEquals("out_of_range", result.kind)
        assertEquals("above_maximum", result.reason)
        assertEquals("1", result.limits.minPayAmount)
        assertEquals("500", result.limits.maxPayAmount)
        assertNull(result.payAmount)
        assertNull(result.receiveAmount)
        assertNull(result.networkFees)
        assertNull(result.durationMinutes)
    }

    @Test
    fun `nullable fee and duration fields stay unavailable`() = runBlocking {
        val fixture = Fixture(
            """{"kind":"quote","payAmount":"10","receiveAmount":"0.02","limits":{"minPayAmount":"1","maxPayAmount":null},
                "networkFees":{"deposit":null,"withdrawal":null},"durationMinutes":null,"warning":"Slow network"}"""
        )
        val request = ExchangerAQuoteRequest.pay(payAsset, receiveAsset, "10")

        val result = fixture.source.quote(request)

        assertNull(result.networkFees?.deposit)
        assertNull(result.networkFees?.withdrawal)
        assertNull(result.durationMinutes)
        assertEquals("Slow network", result.warning)
    }

    @Test
    fun `each request resolves the current configured infrastructure origin`() = runBlocking {
        var baseUrl = "https://first.test/config-path/".toHttpUrl()
        val urls = InfrastructureUrls { baseUrl }
        val fixture = Fixture("""{"assets":[]}""", urls = urls)

        fixture.source.assets()
        baseUrl = "https://second.test/".toHttpUrl()
        fixture.source.assets()

        assertEquals(
            listOf("https://first.test/v1/exchanger-a/assets", "https://second.test/v1/exchanger-a/assets"),
            fixture.backend.requests.map { it.url.toString() }
        )
    }

    @Test
    fun `missing infrastructure configuration fails before HTTP`() = runBlocking {
        val urls = InfrastructureUrls { null }
        val fixture = Fixture("""{"assets":[]}""", urls = urls)

        val error = runCatching { fixture.source.assets() }.exceptionOrNull()

        assertTrue(error is InfrastructureUrlMissingException)
        assertTrue(fixture.backend.requests.isEmpty())
    }

    @Test
    fun `HTTP failures retain status and body for caller classification`() = runBlocking {
        val body = """{"error":{"code":"rate_limited","message":"Try again later"}}"""
        val fixture = Fixture(body, status = 503)
        val request = ExchangerAQuoteRequest.pay(payAsset, receiveAsset, "10")

        val error = runCatching { fixture.source.quote(request) }.exceptionOrNull() as HttpException

        assertEquals(503, error.code())
        assertEquals(body, error.response()?.errorBody()?.string())
        assertEquals(1, fixture.backend.requests.size)
    }

    @Test
    fun `configuration failures and cancellation propagate without sending HTTP`() = runBlocking {
        val errors = listOf(IOException("Config unavailable"), CancellationException("Caller cancelled"))
        for (expected in errors) {
            val urls = InfrastructureUrls { throw expected }
            val fixture = Fixture("""{"assets":[]}""", urls = urls)
            val request = ExchangerAQuoteRequest.receive(payAsset, receiveAsset, "1")

            val actual = runCatching { fixture.source.quote(request) }.exceptionOrNull()

            assertSame(expected, actual)
            assertTrue(fixture.backend.requests.isEmpty())
        }
    }

    @Test
    fun `region check distinguishes access refusals from errors on each entry`() = runBlocking {
        val allowed = Fixture("""{"available":true}""")
        repeat(2) { allowed.source.requireRegionAccess() }
        assertEquals(listOf("/v1/exchanger-a/region-check", "/v1/exchanger-a/region-check"), allowed.backend.requests.map { it.url.encodedPath })

        for (fixture in listOf(Fixture("""{"available":false}"""), Fixture(REGION_REFUSAL, status = 451))) {
            assertTrue(runCatching { fixture.source.requireRegionAccess() }.exceptionOrNull() is SwapRegionUnavailableException)
        }
        for (fixture in listOf(Fixture("{}"), Fixture("""{"available":null}"""))) {
            assertTrue(runCatching { fixture.source.requireRegionAccess() }.exceptionOrNull() is IOException)
        }
        for (fixture in listOf(Fixture("", 451), Fixture(REGION_REFUSAL, 403), Fixture("{}", 503))) {
            val failure = runCatching { fixture.source.requireRegionAccess() }.exceptionOrNull()
            assertTrue(failure != null && failure !is SwapRegionUnavailableException)
        }
    }

    @Test
    fun `order creation propagates non-regional HTTP errors without retrying`() = runBlocking {
        val request = ExchangerAOrderRequest(payAsset, receiveAsset, "12.34", "recipient", "refund")
        for ((status, code) in listOf(
            409 to "amount_out_of_range",
            502 to "upstream_invalid_response",
            503 to "request_timeout",
            451 to "other_reason",
            403 to "region_unavailable",
        )) {
            val fixture = Fixture("""{"error":{"code":"$code"}}""", status)
            val failure = runCatching { fixture.source.createOrder(request) }.exceptionOrNull()
            assertEquals(status, (failure as HttpException).code())
            assertEquals(1, fixture.backend.requests.size)
        }
    }

    @Test
    fun `quote and create map a late regional refusal without repeating the request`() = runBlocking {
        val fixture = Fixture(REGION_REFUSAL, status = 451)
        val quote = ExchangerAQuoteRequest.pay(payAsset, receiveAsset, "12.34")
        val order = ExchangerAOrderRequest(payAsset, receiveAsset, "12.34", "recipient", "refund")
        assertTrue(runCatching { fixture.source.quote(quote) }.exceptionOrNull() is SwapRegionUnavailableException)
        assertTrue(runCatching { fixture.source.createOrder(order) }.exceptionOrNull() is SwapRegionUnavailableException)
        assertEquals(listOf("/v1/exchanger-a/quotes", "/v1/exchanger-a/orders"), fixture.backend.requests.map { it.url.encodedPath })
        assertTrue(fixture.backend.requests.last().body!!.isOneShot())
    }

    @Test
    fun `create sends the precise deposit and both addresses in one POST`() = runBlocking {
        val fixture = Fixture(CREATED_ORDER)
        val order = fixture.source.createOrder(ExchangerAOrderRequest(payAsset, receiveAsset, "12.34", "recipient", "refund"))
        assertEquals("0123456789abcd", order.orderId)
        assertEquals("deposit", order.depositAddress)
        assertEquals(30, order.pollAfterSeconds)
        val request = fixture.backend.requests.single()
        assertEquals("POST", request.method)
        assertTrue(request.body!!.isOneShot())
        assertEquals(
            """{"from":{"chainId":"asset-hub","assetId":1},"to":{"chainId":"bittensor","assetId":0},""" +
                """"payAmount":"12.34","payoutAddress":"recipient","refundAddress":"refund"}""",
            request.bodyText()
        )
    }

    @Test
    fun `create distinguishes a zero polling delay from a missing delay`() = runBlocking {
        val request = ExchangerAOrderRequest(payAsset, receiveAsset, "12.34", "recipient", "refund")
        val terminal = CREATED_ORDER.replace("awaiting_deposit", "completed").replace(":30,", ":0,")
        assertEquals(0, Fixture(terminal).source.createOrder(request).pollAfterSeconds)

        for (json in listOf(CREATED_ORDER.replace("\"pollAfterSeconds\":30,", ""), CREATED_ORDER.replace(":30,", ":null,"))) {
            val fixture = Fixture(json)
            val error = runCatching { fixture.source.createOrder(request) }.exceptionOrNull()
            assertEquals("0123456789abcd", (error as ExchangerAIncompleteOrder).orderId)
            assertEquals(1, fixture.backend.requests.size)
        }
    }

    @Test
    fun `order status stays readable without a region check and validates the path segment`() = runBlocking {
        val id = "0123456789abcd"
        val fixture = Fixture(
            """{"orderId":"$id","state":"on_hold","pollAfterSeconds":300,""" +
                """"payAmount":{"expected":"12.34","actual":"12.34"},"receiveAmount":{"expected":"0.1","actual":null},""" +
                """"refund":{"amount":null,"txHash":null}}"""
        )
        assertTrue(runCatching { fixture.source.orderStatus("../orders") }.exceptionOrNull() is IllegalArgumentException)
        val status = fixture.source.orderStatus(id)
        assertEquals("on_hold", status.state)
        assertEquals("12.34", status.payAmount.actual)
        assertNull(status.receiveAmount.actual)
        assertNull(status.refund.txHash)
        val request = fixture.backend.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/v1/exchanger-a/orders/$id", request.url.encodedPath)
        assertTrue(request.cacheControl.noStore)
    }

    @Test
    fun `status requires both amount objects and the refund object`() = runBlocking {
        val id = "0123456789abcd"
        val details = mapOf("payAmount" to "{}", "receiveAmount" to "{}", "refund" to "{}")
        for (missing in details.keys) {
            val fields = (details - missing).map { (key, value) -> "\"$key\":$value" }.joinToString(",")
            val fixture = Fixture("""{"orderId":"$id","state":"on_hold",$fields}""")
            assertTrue(runCatching { fixture.source.orderStatus(id) }.exceptionOrNull() is IOException)
        }
    }

    @Test
    fun `incomplete create response is never retried and status must identify the requested order`() = runBlocking {
        val fixture = Fixture("""{"orderId":"abcdef01234567","state":"awaiting_deposit"}""")
        val order = ExchangerAOrderRequest(payAsset, receiveAsset, "1", "recipient", "refund")
        val error = runCatching { fixture.source.createOrder(order) }.exceptionOrNull()
        assertEquals("abcdef01234567", (error as ExchangerAIncompleteOrder).orderId)
        assertEquals(1, fixture.backend.requests.size)
        assertTrue(runCatching { fixture.source.orderStatus("0123456789abcd") }.exceptionOrNull() is IOException)
        assertEquals(2, fixture.backend.requests.size)
    }

    @Test
    fun `create preserves the returned order ID and requires it to be present`() = runBlocking {
        val request = ExchangerAOrderRequest(payAsset, receiveAsset, "1", "recipient", "refund")
        val order = Fixture(CREATED_ORDER.replace("0123456789abcd", "Order-123")).source.createOrder(request)
        assertEquals("Order-123", order.orderId)

        for (body in listOf("""{}""", """{"orderId":null}""", """{"orderId":" "}""")) {
            val fixture = Fixture(body)
            val error = runCatching { fixture.source.createOrder(request) }.exceptionOrNull()
            assertTrue(error is IOException && error !is ExchangerAIncompleteOrder)
            assertEquals(1, fixture.backend.requests.size)
        }
    }

    private class Fixture(
        body: String,
        status: Int = 200,
        urls: InfrastructureUrls = InfrastructureUrls { "https://infra.test/".toHttpUrl() }
    ) {

        val backend = Backend(body, status)

        private val client = OkHttpClient.Builder().addInterceptor(backend).build()

        private val apiCreator = NetworkApiCreator(client, "https://placeholder.test/")

        private val api = apiCreator.create(ExchangerAApi::class.java)

        private val gson = com.google.gson.Gson()

        val source = ExchangerASource(api, urls, gson)
    }

    private class Backend(private val body: String, private val status: Int) : Interceptor {

        val requests = mutableListOf<Request>()

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            requests += request
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("Test response")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }
    }

    private fun Request.bodyText(): String {
        val buffer = Buffer()
        requireNotNull(body).writeTo(buffer)
        return buffer.readUtf8()
    }

    companion object {

        private const val REGION_REFUSAL = """{"error":{"code":"region_unavailable","message":"Unavailable"}}"""

        private const val CREATED_ORDER = """{"orderId":"0123456789abcd","state":"awaiting_deposit","pollAfterSeconds":30,""" +
            """"depositAddress":"deposit","payAmount":"12.34","receiveAmount":"0.1","payoutAddress":"recipient","refundAddress":"refund"}"""

        private val QUOTE = """
            {"kind":"quote","payAmount":"100.000001","receiveAmount":"0.0421139",
             "limits":{"minPayAmount":"0.2877999","maxPayAmount":null},
             "networkFees":{"deposit":"0.0017","withdrawal":"0.00006"},
             "durationMinutes":{"min":10,"max":60},"warning":null}
        """.trimIndent()
    }
}
