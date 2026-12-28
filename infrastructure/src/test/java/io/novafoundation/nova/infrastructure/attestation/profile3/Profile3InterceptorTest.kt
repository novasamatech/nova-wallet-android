package io.novafoundation.nova.infrastructure.attestation.profile3

import com.google.gson.Gson
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.awaitCancellation
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Profile3InterceptorTest {

    private class Answer(val status: Int, val body: String = "{}", val challenge: String? = null, val json: Boolean = true)

    private class TrackedBody(text: String, private val json: Boolean) : ResponseBody() {
        var closed = false

        private val bytes = Buffer().writeUtf8(text)

        private val source = object : ForwardingSource(bytes) {
            override fun close() {
                closed = true
                super.close()
            }
        }.buffer()

        override fun contentType() = (if (json) "application/json" else "text/html").toMediaType()
        override fun contentLength() = -1L
        override fun source(): BufferedSource = source
    }

    private class Backend(vararg answers: Answer) : Interceptor {
        private val answers = ArrayDeque(answers.toList())

        val sent = mutableListOf<Request>()

        val bodies = mutableListOf<TrackedBody>()

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            sent += request
            val answer = answers.removeFirst()
            val body = TrackedBody(answer.body, answer.json)
            bodies += body
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(answer.status)
                .message("test")
                .body(body)
                .header("Content-Type", body.contentType().toString())
                .apply { answer.challenge?.let { header("WWW-Authenticate", it) } }
                .build()
        }
    }

    private class Provider : Profile3AccessTokenProvider {
        val clock = TestTokenClock()

        val random = Profile3TokenRandom { 0.0 }

        val factory = Profile3TokenRecordFactory(clock, random)

        val scope = Profile3TokenScope("https://infra.test", "client", 1)

        val invalidated = mutableListOf<Profile3TokenRecord>()

        val responses = mutableListOf<Int>()

        val retryAfterValues = mutableListOf<String?>()

        var calls = 0

        var waitForever = false

        var failAtCall: Int? = null

        var cancelBootstrap = false

        var rejectAdmission = false

        var admissions = 0

        override suspend fun beforeNetwork(origin: HttpUrl) {
            admissions += 1
            if (rejectAdmission) throw IOException("Rate cooldown")
        }

        override suspend fun token(origin: HttpUrl): Profile3TokenRecord {
            calls += 1
            if (cancelBootstrap) throw CancellationException("Cancelled")
            if (waitForever) awaitCancellation()
            if (calls == failAtCall) throw IOException("Bootstrap unavailable")
            return factory.create(scope, "opaque-$calls", 1, 301, clock.now, clock.boot)
        }

        override suspend fun invalidate(record: Profile3TokenRecord) {
            invalidated += record
        }

        override suspend fun recordResponse(record: Profile3TokenRecord, status: Int, code: String?, retryAfter: String?) {
            responses += status
            retryAfterValues += retryAfter
        }
    }

    private val gson = Gson()

    private val request = Request.Builder().url("https://infra.test/v1/bittensor/subnets?page=1").build()

    private fun execute(provider: Provider, backend: Backend, request: Request = this.request, timeout: Long = 150_000): Response {
        val authenticator = Profile3Authenticator(provider = provider, gson = gson)
        val interceptor = Profile3Interceptor(authenticator = authenticator, bootstrapTimeoutMillis = timeout)
        val client = OkHttpClient.Builder().addInterceptor(interceptor).addInterceptor(backend).build()
        return client.newCall(request).execute()
    }

    @Test
    fun `business request has one bearer and no legacy proof headers`() {
        val provider = Provider()
        val backend = Backend(Answer(200))
        val request = request.newBuilder()
            .addHeader("Authorization", "old")
            .addHeader("X-Attestation-Profile", "2")
            .addHeader("X-Client-Id", "old")
            .addHeader("X-Challenge", "old")
            .addHeader("X-Signature", "old")
            .addHeader("X-App-Attest-Assertion", "old")
            .build()
        execute(provider, backend, request).close()
        assertEquals(listOf("Bearer opaque-1"), backend.sent.single().headers.values("Authorization"))
        assertFalse(backend.sent.single().headers.names().any { it.startsWith("X-", ignoreCase = true) })
    }

    @Test
    fun `valid invalid_token signal retries once preserving method path query body and headers`() {
        val provider = Provider()
        val backend = Backend(Answer(401, INVALID, CHALLENGE), Answer(200))
        val request = request.newBuilder().header("X-Request-ID", "operation").post("payload".toRequestBody()).build()
        execute(provider, backend, request).close()
        assertEquals(2, backend.sent.size)
        assertEquals(1, provider.invalidated.size)
        assertTrue(backend.bodies.first().closed)
        assertEquals(listOf("Bearer opaque-1", "Bearer opaque-2"), backend.sent.map { it.header("Authorization") })
        backend.sent.forEach {
            assertEquals(request.url, it.url)
            assertEquals("POST", it.method)
            assertEquals("operation", it.header("X-Request-ID"))
            val buffer = Buffer()
            it.body!!.writeTo(buffer)
            assertEquals("payload", buffer.readUtf8())
        }
    }

    @Test
    fun `second rejection invalidates second token but never refreshes or sends a third request`() {
        val provider = Provider()
        val backend = Backend(Answer(401, INVALID, CHALLENGE), Answer(401, INVALID, CHALLENGE))
        execute(provider, backend).use { assertEquals(401, it.code) }
        assertEquals(2, provider.calls)
        assertEquals(2, provider.invalidated.size)
        assertEquals(2, backend.sent.size)
    }

    @Test
    fun `generic missing header malformed or nonJSON 401 never refreshes`() {
        val answers = listOf(
            Answer(401, INVALID),
            Answer(401, "{}", CHALLENGE),
            Answer(401, "{broken", CHALLENGE),
            Answer(401, "{error:{code:invalid_token}}", CHALLENGE),
            Answer(401, INVALID + " trailing", CHALLENGE),
            Answer(401, INVALID, CHALLENGE, json = false),
            Answer(401, "{\"error\":{\"code\":\"unknown_client\"}}", CHALLENGE)
        )
        answers.forEach { answer ->
            val provider = Provider()
            val backend = Backend(answer)
            execute(provider, backend).close()
            assertEquals(1, provider.calls)
            assertTrue(provider.invalidated.isEmpty())
        }
    }

    @Test
    fun `HEAD requires status and challenge only`() {
        val provider = Provider()
        val backend = Backend(Answer(401, "", CHALLENGE), Answer(200))
        execute(provider, backend, request.newBuilder().head().build()).close()
        assertEquals(2, provider.calls)
        assertEquals(1, provider.invalidated.size)
    }

    @Test
    fun `400 403 429 and 503 do not trigger bearer renewal`() {
        listOf(400, 403, 429, 503).forEach { status ->
            val provider = Provider()
            val backend = Backend(Answer(status, INVALID, CHALLENGE))
            execute(provider, backend).close()
            assertEquals(1, provider.calls)
            assertTrue(provider.invalidated.isEmpty())
            if (status == 429 || status == 503) assertEquals(listOf(status), provider.responses)
        }
    }

    @Test
    fun `RPC capacity 429 preserves the response without recording a shared cooldown`() {
        val provider = Provider()
        val body = """{"jsonrpc":"2.0","id":1,"error":{"code":-32005,"message":"capacity exhausted"}}"""
        val backend = Backend(Answer(status = 429, body = body))
        executeNetwork(provider, backend).use { response ->
            assertEquals(429, response.code)
            assertEquals(body, response.body!!.string())
        }
        assertEquals(1, provider.calls)
        assertEquals(1, backend.sent.size)
        assertTrue(provider.responses.isEmpty())
        assertTrue(provider.invalidated.isEmpty())
    }

    @Test
    fun `failed renewal closes denied response without reusing rejected bearer`() {
        val provider = Provider().apply { failAtCall = 2 }
        val backend = Backend(Answer(401, INVALID, CHALLENGE))
        assertTrue(runCatching { execute(provider, backend) }.exceptionOrNull() is IOException)
        assertEquals(1, backend.sent.size)
        assertTrue(backend.bodies.single().closed)
    }

    @Test
    fun `one shot body is authenticated but never replayed`() {
        val provider = Provider()
        val backend = Backend(Answer(401, INVALID, CHALLENGE))
        val body = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun isOneShot() = true
            override fun writeTo(sink: okio.BufferedSink) { sink.writeUtf8("stream") }
        }
        execute(provider, backend, request.newBuilder().post(body).build()).close()
        assertEquals("Bearer opaque-1", backend.sent.single().header("Authorization"))
        assertEquals(1, provider.calls)
        assertEquals(1, provider.invalidated.size)
    }

    @Test
    fun `foreign origin never receives a bearer`() {
        val provider = Provider()
        val backend = Backend(Answer(200))
        val foreign = request.newBuilder().url("https://foreign.test/").build()
        assertTrue(runCatching { execute(provider, backend, foreign) }.exceptionOrNull() is IOException)
        assertTrue(backend.sent.isEmpty())
    }

    @Test
    fun `bootstrap timeout becomes an IOException rather than crashing okhttp dispatcher`() {
        val provider = Provider().apply { waitForever = true }
        val backend = Backend(Answer(200))
        assertTrue(runCatching { execute(provider, backend, timeout = 20) }.exceptionOrNull() is IOException)
        assertTrue(backend.sent.isEmpty())
    }

    @Test
    fun `cached HTTP leaves admission to the network interceptor`() {
        val provider = Provider().apply { rejectAdmission = true }
        val backend = Backend(Answer(200))
        execute(provider, backend).use { assertEquals(200, it.code) }
        assertEquals(0, provider.admissions)
    }

    @Test
    fun `a denial truncated after a valid JSON prefix does not invalidate the token`() {
        val provider = Provider()
        val oversized = INVALID.padEnd(4096) + "trailing"
        val backend = Backend(Answer(status = 401, body = oversized, challenge = CHALLENGE))
        execute(provider, backend).use { assertEquals(401, it.code) }
        assertTrue(provider.invalidated.isEmpty())
        assertEquals(1, backend.sent.size)
    }

    private fun executeNetwork(
        provider: Provider,
        backend: Interceptor,
        request: Request = this.request,
        timeout: Long = 150_000,
        endpoint: suspend () -> HttpUrl = { "https://infra.test/v1/resource".toHttpUrl() }
    ): Response {
        val authenticator = Profile3Authenticator(provider = provider, gson = gson)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val call = Profile3HttpCall(chain = chain, authenticator = authenticator, bootstrapTimeoutMillis = timeout)
                call.executeNetwork { chain.request().newBuilder().url(endpoint()).build() }
            }
            .addInterceptor(backend)
            .build()
        return client.newCall(request).execute()
    }

    @Test
    fun `network bootstrap and admission failures permit fallback without sending an RPC`() {
        val providers = listOf(
            Provider().apply { failAtCall = 1 },
            Provider().apply { rejectAdmission = true },
            Provider().apply { waitForever = true }
        )
        providers.forEach { provider ->
            val backend = Backend(Answer(200))
            val failure = runCatching { executeNetwork(provider, backend, timeout = 20) }.exceptionOrNull()
            assertTrue(failure is Profile3PreparationException)
            assertTrue(backend.sent.isEmpty())
        }
        val provider = Provider()
        val backend = Backend(Answer(200))
        val failure = runCatching {
            executeNetwork(provider, backend) { throw IOException("Missing endpoint") }
        }.exceptionOrNull()
        assertTrue(failure is Profile3PreparationException)
        assertEquals(0, provider.calls)
        assertTrue(backend.sent.isEmpty())
    }

    @Test
    fun `cancelled bootstrap never permits fallback`() {
        val provider = Provider().apply { cancelBootstrap = true }
        val backend = Backend(Answer(200))
        val failure = runCatching { executeNetwork(provider, backend) }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertFalse(failure is Profile3PreparationException)
        assertTrue(backend.sent.isEmpty())
    }

    @Test
    fun `cancelled HTTP call never permits fallback`() {
        val provider = Provider()
        val backend = Backend(Answer(200))
        val authenticator = Profile3Authenticator(provider = provider, gson = gson)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                chain.call().cancel()
                val call = Profile3HttpCall(chain = chain, authenticator = authenticator, bootstrapTimeoutMillis = 5_000)
                call.executeNetwork { chain.request() }
            }
            .addInterceptor(backend)
            .build()
        val failure = runCatching { client.newCall(request).execute() }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertFalse(failure is Profile3PreparationException)
        assertTrue(backend.sent.isEmpty())
    }

    @Test
    fun `uncached call authenticates resolved endpoint and admits each token attempt`() {
        val provider = Provider()
        val backend = Backend(Answer(status = 401, body = INVALID, challenge = CHALLENGE), Answer(200))
        executeNetwork(provider, backend).close()
        assertEquals(2, provider.admissions)
        assertEquals(2, backend.sent.size)
        assertTrue(backend.sent.all { it.url.toString() == "https://infra.test/v1/resource" })
        assertEquals(listOf("Bearer opaque-1", "Bearer opaque-2"), backend.sent.map { it.header("Authorization") })
    }

    @Test
    fun `network loss and renewal failure never claim that submission was absent`() {
        val provider = Provider()
        val backend = Interceptor { throw IOException("Lost response") }
        val failure = runCatching { executeNetwork(provider, backend) }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertFalse(failure is Profile3PreparationException)

        val renewalProvider = Provider().apply { failAtCall = 2 }
        val denial = Backend(Answer(status = 401, body = INVALID, challenge = CHALLENGE))
        val renewalFailure = runCatching { executeNetwork(renewalProvider, denial) }.exceptionOrNull()
        assertTrue(renewalFailure is IOException)
        assertFalse(renewalFailure is Profile3PreparationException)
        assertEquals(1, denial.sent.size)
        assertTrue(denial.bodies.single().closed)
    }

    @Test
    fun `uncached one shot request is admitted once and never replayed`() {
        val provider = Provider()
        val backend = Backend(Answer(status = 401, body = INVALID, challenge = CHALLENGE))
        val body = object : RequestBody() {
            override fun contentType() = "application/json".toMediaType()
            override fun isOneShot() = true
            override fun writeTo(sink: okio.BufferedSink) { sink.writeUtf8("signed-rpc") }
        }
        executeNetwork(provider, backend, request.newBuilder().post(body).build()).close()
        assertEquals(1, backend.sent.size)
        assertEquals(1, provider.admissions)
        assertEquals(1, provider.invalidated.size)
    }

    @Test
    fun `network authorization checks token origin and cooldown`() = runBlocking {
        val provider = Provider()
        val authenticator = Profile3Authenticator(provider = provider, gson = gson)
        val record = authenticator.authorizeNetwork("https://infra.test/v1/resource".toHttpUrl())
        assertEquals("opaque-1", record.accessToken)
        assertEquals(1, provider.admissions)
        val foreign = runCatching { authenticator.authorizeNetwork("https://foreign.test/".toHttpUrl()) }.exceptionOrNull()
        assertTrue(foreign is IOException)
        assertEquals(1, provider.admissions)
        provider.rejectAdmission = true
        assertTrue(runCatching { authenticator.authorizeNetwork("https://infra.test/".toHttpUrl()) }.exceptionOrNull() is IOException)
    }

    @Test
    fun `bearer denial requires JSON strict body status and exactly one bearer challenge`() = runBlocking {
        val provider = Provider()
        val authenticator = Profile3Authenticator(provider = provider, gson = gson)
        val record = provider.token("https://infra.test/".toHttpUrl())
        val headers = mapOf("content-type" to listOf("application/json"), "www-authenticate" to listOf(CHALLENGE))
        authenticator.recordResponse(record, 401, headers, INVALID.toByteArray())
        assertEquals(listOf(record), provider.invalidated)
        provider.invalidated.clear()
        listOf("{broken", "{error:{code:invalid_token}}", INVALID + " trailing", "{}", INVALID + " ".repeat(4096)).forEach { body ->
            authenticator.recordResponse(record, 401, headers, body.toByteArray())
        }
        authenticator.recordResponse(record, 401, headers - "www-authenticate", INVALID.toByteArray())
        authenticator.recordResponse(record, 401, headers + ("content-type" to listOf("text/html")), INVALID.toByteArray())
        authenticator.recordResponse(record, 401, headers + ("www-authenticate" to listOf(CHALLENGE, CHALLENGE)), INVALID.toByteArray())
        authenticator.recordResponse(record, 403, headers, INVALID.toByteArray())
        assertTrue(provider.invalidated.isEmpty())
        val limitedHeaders = headers + ("retry-after" to listOf("17"))
        authenticator.recordResponse(record, 429, limitedHeaders, null)
        authenticator.recordResponse(record, 503, headers, null)
        assertEquals(listOf(429, 503), provider.responses)
        assertEquals(listOf("17", null), provider.retryAfterValues)
    }

    private companion object {
        const val INVALID = "{\"error\":{\"code\":\"invalid_token\"}}"
        const val CHALLENGE = "Bearer error=\"invalid_token\""
    }
}
