package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.common.data.network.NetworkApiCreator
import io.novafoundation.nova.common.data.network.NoHttpLogging
import retrofit2.Invocation
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal.State
import io.novafoundation.nova.infrastructure.InfrastructureUrlMissingException
import io.novafoundation.nova.infrastructure.InfrastructureUrls
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import java.io.IOException
import java.util.Locale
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
        assertEquals(ORDER_KEY, order.orderKey)
        assertEquals("deposit", order.depositAddress)
        assertEquals(30, order.pollAfterSeconds)
        val request = fixture.backend.requests.single()
        assertEquals("POST", request.method)
        assertTrue(request.body!!.isOneShot())
        assertTrue(request.tag(Invocation::class.java)!!.method().isAnnotationPresent(NoHttpLogging::class.java))
        assertNull(request.header("X-Order-Key"))
        assertEquals(
            """{"from":{"chainId":"asset-hub","assetId":1},"to":{"chainId":"bittensor","assetId":0},""" +
                """"payAmount":"12.34","payoutAddress":"recipient","refundAddress":"refund"}""",
            request.bodyText()
        )
    }

    @Test
    fun `an absent or malformed order key cannot authorize a deposit`() = runBlocking {
        val missing = CREATED_ORDER.replace("\"orderKey\":\"$ORDER_KEY\",", "")
        val malformed = listOf("", " ", "k1_bad", "k0_" + "a".repeat(22), "k1_" + "!".repeat(22))
        for (body in listOf(missing) + malformed.map { CREATED_ORDER.replace(ORDER_KEY, it) }) {
            val fixture = Fixture(body)
            val failure = runCatching { fixture.source.createOrder(orderRequest()) }.exceptionOrNull()
            assertTrue(failure is ExchangerAIncompleteOrder)
            assertNull((failure as ExchangerAIncompleteOrder).orderKey)
            assertEquals(1, fixture.backend.requests.size)
        }
    }

    @Test
    fun `a malformed key cannot be sent to the order endpoint`() = runBlocking {
        val fixture = Fixture(CREATED_ORDER)
        val failure = runCatching { fixture.source.orderStatus("0123456789abcd", "invalid") }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertTrue(fixture.backend.requests.isEmpty())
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
        assertTrue(runCatching { fixture.source.orderStatus("../orders", ORDER_KEY) }.exceptionOrNull() is IllegalArgumentException)
        val status = fixture.source.orderStatus(id, ORDER_KEY)
        assertEquals("on_hold", status.state)
        assertEquals("12.34", status.payAmount.actual)
        assertNull(status.receiveAmount.actual)
        assertNull(status.refund.txHash)
        val request = fixture.backend.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/v1/exchanger-a/orders/$id", request.url.encodedPath)
        assertEquals(ORDER_KEY, request.header("X-Order-Key"))
        assertTrue(request.cacheControl.noCache)
        assertTrue(request.tag(Invocation::class.java)!!.method().isAnnotationPresent(NoHttpLogging::class.java))
        assertTrue(request.cacheControl.noStore)
    }

    @Test
    fun `status requires both amount objects and the refund object`() = runBlocking {
        val id = "0123456789abcd"
        val details = mapOf("payAmount" to "{}", "receiveAmount" to "{}", "refund" to "{}")
        for (missing in details.keys) {
            val fields = (details - missing).map { (key, value) -> "\"$key\":$value" }.joinToString(",")
            val fixture = Fixture("""{"orderId":"$id","state":"on_hold",$fields}""")
            assertTrue(runCatching { fixture.source.orderStatus(id, ORDER_KEY) }.exceptionOrNull() is IOException)
        }
    }

    @Test
    fun `incomplete create response is never retried and status must identify the requested order`() = runBlocking {
        val fixture = Fixture("""{"orderId":"abcdef01234567","state":"awaiting_deposit"}""")
        val order = ExchangerAOrderRequest(payAsset, receiveAsset, "1", "recipient", "refund")
        val error = runCatching { fixture.source.createOrder(order) }.exceptionOrNull()
        assertEquals("abcdef01234567", (error as ExchangerAIncompleteOrder).orderId)
        assertEquals(1, fixture.backend.requests.size)
        assertTrue(runCatching { fixture.source.orderStatus("0123456789abcd", ORDER_KEY) }.exceptionOrNull() is IOException)
        assertEquals(2, fixture.backend.requests.size)
    }

    @Test
    fun `an order ID that cannot be queried blocks the deposit and retains the returned key`() = runBlocking {
        val fixture = Fixture(CREATED_ORDER.replace("0123456789abcd", "Order-123"))
        val failure = runCatching { fixture.source.createOrder(orderRequest()) }.exceptionOrNull()
        assertTrue(failure is ExchangerAIncompleteOrder)
        assertEquals("Order-123", (failure as ExchangerAIncompleteOrder).orderId)
        assertEquals(ORDER_KEY, failure.orderKey)
        assertEquals(1, fixture.backend.requests.size)
    }

    @Test
    fun `create requires an order ID`() = runBlocking {
        val request = orderRequest()

        for (body in listOf("""{}""", """{"orderId":null}""", """{"orderId":" "}""")) {
            val fixture = Fixture(body)
            val error = runCatching { fixture.source.createOrder(request) }.exceptionOrNull()
            assertTrue(error is IOException && error !is ExchangerAIncompleteOrder)
            assertEquals(1, fixture.backend.requests.size)
        }
    }

    @Test
    fun `every simulation scenario sends one lowercase quote header`() = runBlocking {
        val request = ExchangerAQuoteRequest.pay(payAsset, receiveAsset, "12.34")
        for (simulation in ChangeNowSimulation.selectable.filter { it != ChangeNowSimulation.DISABLED }) {
            val fixture = Fixture(body = QUOTE, urls = developmentUrls())

            fixture.source.quote(request = request, simulation = simulation)

            val sent = fixture.backend.requests.single()
            assertEquals(listOf(simulation.name.lowercase(Locale.ROOT)), sent.headers.values("X-Nova-Simulation"))
            assertEquals("/v1/exchanger-a/quotes", sent.url.encodedPath)
        }
    }

    @Test
    fun `every simulation scenario creates only a simulated order in one POST`() = runBlocking {
        for (simulation in ChangeNowSimulation.selectable.filter { it != ChangeNowSimulation.DISABLED }) {
            val fixture = Fixture(body = SIMULATED_ORDER, urls = developmentUrls())

            val order = fixture.source.createOrder(request = orderRequest(), simulation = simulation)

            assertEquals(SIMULATED_ID, order.orderId)
            val sent = fixture.backend.requests.single()
            assertEquals(listOf(simulation.name.lowercase(Locale.ROOT)), sent.headers.values("X-Nova-Simulation"))
            assertEquals("POST", sent.method)
            assertTrue(sent.body!!.isOneShot())
        }
    }

    @Test
    fun `ordinary quotes orders assets and region checks omit simulation headers`() = runBlocking {
        val quote = Fixture(QUOTE)
        quote.source.quote(ExchangerAQuoteRequest.pay(payAsset, receiveAsset, "12.34"))
        val order = Fixture(CREATED_ORDER)
        order.source.createOrder(orderRequest())
        val assets = Fixture("""{"assets":[]}""")
        assets.source.assets()
        val region = Fixture("""{"available":true}""")
        region.source.requireRegionAccess()

        for (fixture in listOf(quote, order, assets, region)) {
            assertNull(fixture.backend.requests.single().header("X-Nova-Simulation"))
        }
    }

    @Test
    fun `unsupported stored scenario cannot create orders but can still read a simulated ID`() = runBlocking {
        val fixture = Fixture(body = orderStatusBody(SIMULATED_ID), urls = developmentUrls())
        val scenario = ChangeNowSimulation.UNSUPPORTED
        val quote = ExchangerAQuoteRequest.pay(payAsset, receiveAsset, "12.34")

        assertTrue(runCatching { fixture.source.quote(quote, scenario) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { fixture.source.createOrder(orderRequest(), scenario) }.exceptionOrNull() is IOException)
        assertTrue(fixture.backend.requests.isEmpty())
        fixture.source.orderStatus(SIMULATED_ID, ORDER_KEY, scenario)
        assertNull(fixture.backend.requests.single().header("X-Nova-Simulation"))
    }

    @Test
    fun `simulation cannot be requested outside the exact development origin`() = runBlocking {
        val rejectedOrigins = listOf(
            "https://nova-infra.novasama-tech.org/",
            "http://nova-infra-dev.novasama-tech.org/",
            "https://nova-infra-dev.novasama-tech.org:8443/",
            "https://nova-infra-dev.novasama-tech.org.example.com/",
            "https://user@nova-infra-dev.novasama-tech.org/",
        )
        for (origin in rejectedOrigins) {
            val fixture = Fixture(body = SIMULATED_ORDER, urls = InfrastructureUrls { origin.toHttpUrl() })
            val quote = ExchangerAQuoteRequest.pay(payAsset, receiveAsset, "12.34")

            assertTrue(runCatching { fixture.source.quote(quote, ChangeNowSimulation.COMPLETED) }.exceptionOrNull() is IOException)
            assertTrue(runCatching { fixture.source.createOrder(orderRequest(), ChangeNowSimulation.COMPLETED) }.exceptionOrNull() is IOException)
            assertTrue(runCatching { fixture.source.orderStatus(SIMULATED_ID, ORDER_KEY, ChangeNowSimulation.COMPLETED) }.exceptionOrNull() is IOException)
            assertTrue(runCatching { fixture.source.orderStatus(SIMULATED_ID, ORDER_KEY) }.exceptionOrNull() is IOException)
            assertTrue(fixture.backend.requests.isEmpty())
        }
    }

    @Test
    fun `release builds cannot send simulation requests even to the development origin`() = runBlocking {
        val fixture = Fixture(body = SIMULATED_ORDER, urls = developmentUrls(), debug = false)
        val quote = ExchangerAQuoteRequest.pay(payAsset, receiveAsset, "12.34")

        assertTrue(runCatching { fixture.source.quote(quote, ChangeNowSimulation.COMPLETED) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { fixture.source.createOrder(orderRequest(), ChangeNowSimulation.COMPLETED) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { fixture.source.orderStatus(SIMULATED_ID, ORDER_KEY) }.exceptionOrNull() is IOException)
        assertTrue(fixture.backend.requests.isEmpty())
    }

    @Test
    fun `simulation requires a simulated order ID before accepting incomplete responses`() = runBlocking {
        val bodies = listOf(
            CREATED_ORDER,
            """{"orderId":"0123456789abcd"}""",
            SIMULATED_ORDER.replace(SIMULATED_ID, "simulated0123456789abcg"),
            SIMULATED_ORDER.replace(SIMULATED_ID, "simulated0123456789abc"),
        )
        for (body in bodies) {
            val fixture = Fixture(body = body, urls = developmentUrls())

            val error = runCatching { fixture.source.createOrder(orderRequest(), ChangeNowSimulation.COMPLETED) }.exceptionOrNull()

            assertTrue(error is IOException && error !is ExchangerAIncompleteOrder)
            assertEquals(1, fixture.backend.requests.size)
        }
    }

    @Test
    fun `ordinary order creation rejects a simulated response`() = runBlocking {
        val fixture = Fixture(body = SIMULATED_ORDER, urls = developmentUrls())

        val error = runCatching { fixture.source.createOrder(orderRequest()) }.exceptionOrNull()

        assertTrue(error is IOException && error !is ExchangerAIncompleteOrder)
        assertEquals(1, fixture.backend.requests.size)
    }

    @Test
    fun `simulated HTTP errors propagate once without falling back to real requests`() = runBlocking {
        val body = """{"error":{"code":"rate_limited","message":"Try again later"}}"""
        val fixture = Fixture(body = body, status = 503, urls = developmentUrls())

        val error = runCatching {
            fixture.source.createOrder(request = orderRequest(), simulation = ChangeNowSimulation.RATE_LIMITED)
        }.exceptionOrNull() as HttpException

        assertEquals(503, error.code())
        assertEquals(body, error.response()?.errorBody()?.string())
        assertEquals("rate_limited", fixture.backend.requests.single().header("X-Nova-Simulation"))
    }

    @Test
    fun `simulated status paths distinguish final results from orders still requiring tracking`() = runBlocking {
        val states = mapOf(
            ChangeNowSimulation.COMPLETED to State.COMPLETED,
            ChangeNowSimulation.REFUNDED to State.REFUNDED,
            ChangeNowSimulation.FAILED to State.FAILED,
            ChangeNowSimulation.EXPIRED to State.EXPIRED,
            ChangeNowSimulation.ON_HOLD to State.ON_HOLD,
            ChangeNowSimulation.UNKNOWN to State.UNKNOWN,
        )
        for ((scenario, expected) in states) {
            val name = scenario.name.lowercase(Locale.ROOT)
            val delay = when (scenario) {
                ChangeNowSimulation.ON_HOLD -> 300
                ChangeNowSimulation.UNKNOWN -> 60
                else -> null
            }
            val body = """{"orderId":"$SIMULATED_ID","state":"$name","pollAfterSeconds":$delay,"payAmount":{},"receiveAmount":{},"refund":{}}"""
            val fixture = Fixture(body = body, urls = developmentUrls())

            val status = fixture.source.orderStatus(orderKey = ORDER_KEY, orderId = SIMULATED_ID, simulation = scenario)

            assertEquals(expected, mapRemoteOrderStateToLocal(status.state))
            assertEquals(expected in finalProviderStates, status.pollAfterSeconds == null)
            assertEquals(name, fixture.backend.requests.single().header("X-Nova-Simulation"))
        }
    }

    @Test
    fun `simulation failures at quote creation or polling never retry in real mode`() = runBlocking {
        val failures = mapOf(
            ChangeNowSimulation.PAIR_UNAVAILABLE to 409,
            ChangeNowSimulation.INVALID_ADDRESS to 400,
            ChangeNowSimulation.ORDER_NOT_FOUND to 404,
            ChangeNowSimulation.RATE_LIMITED to 503,
            ChangeNowSimulation.PROVIDER_UNAVAILABLE to 503,
            ChangeNowSimulation.UPSTREAM_UNAVAILABLE to 502,
            ChangeNowSimulation.UPSTREAM_INVALID_RESPONSE to 502,
        )
        for ((scenario, code) in failures) {
            val name = scenario.name.lowercase(Locale.ROOT)
            val body = """{"error":{"code":"$name","message":"Unavailable"}}"""
            val fixture = Fixture(body = body, status = code, urls = developmentUrls())
            val error = runCatching {
                when (scenario) {
                    ChangeNowSimulation.INVALID_ADDRESS -> fixture.source.createOrder(request = orderRequest(), simulation = scenario)
                    ChangeNowSimulation.ORDER_NOT_FOUND -> fixture.source.orderStatus(orderKey = ORDER_KEY, orderId = SIMULATED_ID, simulation = scenario)
                    else -> {
                        val request = ExchangerAQuoteRequest.pay(payAsset, receiveAsset, "12.34")
                        fixture.source.quote(request = request, simulation = scenario)
                    }
                }
            }.exceptionOrNull() as HttpException

            assertEquals(code, error.code())
            assertEquals(body, error.response()?.errorBody()?.string())
            assertEquals(name, fixture.backend.requests.single().header("X-Nova-Simulation"))
        }
    }

    @Test
    fun `saved simulated orders can be read with a chosen scenario or with simulation disabled`() = runBlocking {
        for (simulation in ChangeNowSimulation.selectable) {
            val fixture = Fixture(body = orderStatusBody(SIMULATED_ID), urls = developmentUrls())

            val status = fixture.source.orderStatus(orderKey = ORDER_KEY, orderId = SIMULATED_ID, simulation = simulation)

            assertEquals(SIMULATED_ID, status.orderId)
            val sent = fixture.backend.requests.single()
            val expected = simulation.takeUnless { it == ChangeNowSimulation.DISABLED }?.name?.lowercase(Locale.ROOT)
            assertEquals(expected, sent.header("X-Nova-Simulation"))
            assertTrue(sent.cacheControl.noStore)
        }
    }

    @Test
    fun `real order status ignores a selected simulation and remains readable on any configured origin`() = runBlocking {
        val id = "0123456789abcd"
        val fixture = Fixture(body = orderStatusBody(id), debug = false)

        val status = fixture.source.orderStatus(orderKey = ORDER_KEY, orderId = id, simulation = ChangeNowSimulation.FAILED)

        assertEquals(id, status.orderId)
        assertNull(fixture.backend.requests.single().header("X-Nova-Simulation"))
    }

    private fun orderRequest() = ExchangerAOrderRequest(
        from = payAsset,
        to = receiveAsset,
        payAmount = "12.34",
        payoutAddress = "recipient",
        refundAddress = "refund",
    )

    private fun developmentUrls() = InfrastructureUrls { "https://nova-infra-dev.novasama-tech.org/".toHttpUrl() }

    private fun orderStatusBody(orderId: String): String =
        """{"orderId":"$orderId","state":"on_hold","pollAfterSeconds":300,"payAmount":{},"receiveAmount":{},"refund":{}}"""

    private class Fixture(
        body: String,
        status: Int = 200,
        urls: InfrastructureUrls = InfrastructureUrls { "https://infra.test/".toHttpUrl() },
        debug: Boolean = true,
    ) {

        val backend = Backend(body, status)

        private val client = OkHttpClient.Builder().addInterceptor(backend).build()

        private val apiCreator = NetworkApiCreator(client, "https://placeholder.test/")

        private val api = apiCreator.create(ExchangerAApi::class.java)

        private val gson = com.google.gson.Gson()

        val source = ExchangerASource(api = api, infrastructureUrls = urls, gson = gson, debug = debug)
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

        private const val ORDER_KEY = "k1_iSKoOyjcf69wGVFavLgErQ"

        private const val CREATED_ORDER = """{"orderId":"0123456789abcd","orderKey":"$ORDER_KEY","state":"awaiting_deposit","pollAfterSeconds":30,""" +
            """"depositAddress":"deposit","payAmount":"12.34","receiveAmount":"0.1","payoutAddress":"recipient","refundAddress":"refund"}"""

        private const val SIMULATED_ID = "simulated0123456789abcd"

        private val SIMULATED_ORDER = CREATED_ORDER.replace("0123456789abcd", SIMULATED_ID)

        private val QUOTE = """
            {"kind":"quote","payAmount":"100.000001","receiveAmount":"0.0421139",
             "limits":{"minPayAmount":"0.2877999","maxPayAmount":null},
             "networkFees":{"deposit":"0.0017","withdrawal":"0.00006"},
             "durationMinutes":{"min":10,"max":60},"warning":null}
        """.trimIndent()
    }
}
