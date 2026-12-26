package io.novafoundation.nova.runtime.ethereum

import com.google.gson.Gson
import io.novafoundation.nova.infrastructure.InfrastructureUrls
import io.novafoundation.nova.infrastructure.attestation.AttestationRefusedException
import io.novafoundation.nova.infrastructure.attestation.AttestationUnsupportedException
import io.novafoundation.nova.infrastructure.attestation.profile3.Profile3AccessTokenProvider
import io.novafoundation.nova.infrastructure.attestation.profile3.Profile3Authenticator
import io.novafoundation.nova.infrastructure.attestation.profile3.Profile3TokenClock
import io.novafoundation.nova.infrastructure.attestation.profile3.Profile3TokenRandom
import io.novafoundation.nova.infrastructure.attestation.profile3.Profile3TokenRecord
import io.novafoundation.nova.infrastructure.attestation.profile3.Profile3TokenRecordFactory
import io.novafoundation.nova.infrastructure.attestation.profile3.Profile3TokenScope
import io.novafoundation.nova.core_db.model.chain.ChainNodeLocal
import io.novafoundation.nova.runtime.ext.ChainIds
import io.novafoundation.nova.runtime.multiNetwork.chain.mappers.mapChainNodesFromLocal
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.connection.ConnectionSecrets
import io.novafoundation.nova.runtime.multiNetwork.connection.Web3ApiPool
import io.novafoundation.nova.runtime.multiNetwork.connection.autobalance.strategy.NodeSelectionStrategyProvider
import io.novafoundation.nova.test_shared.whenever
import java.io.IOException
import java.math.BigInteger
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.ExecutionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request as HttpRequest
import okhttp3.Response as HttpResponse
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.web3j.protocol.core.BatchRequest
import org.web3j.protocol.core.Request
import org.web3j.protocol.core.methods.response.EthBlockNumber
import org.web3j.protocol.core.methods.response.EthSendTransaction
import org.web3j.protocol.exceptions.ClientConnectionException

class EvmRpcProxyTest {

    private class TokenClock : Profile3TokenClock {
        override fun elapsedRealtimeMillis() = 1_000L

        override fun bootCount() = 1
    }

    private class TokenProvider(
        private val tokenRecordFactory: Profile3TokenRecordFactory,
        private val failure: IOException? = null,
        private val timeoutOnRenewal: Boolean = false
    ) : Profile3AccessTokenProvider {

        private var invalidated = false

        override suspend fun token(origin: HttpUrl): Profile3TokenRecord {
            assertEquals("infra.test", origin.host)
            failure?.let { throw it }
            if (invalidated && timeoutOnRenewal) withTimeout(10) { awaitCancellation() }
            return tokenRecordFactory.create(
                scope = Profile3TokenScope(origin = "https://infra.test", clientId = "test-client", generation = 1),
                accessToken = "test-bearer",
                issuedAtSeconds = 1,
                expiresAtSeconds = 301,
                issuanceStartElapsedRealtimeMillis = 1_000,
                bootCount = 1
            )
        }

        override suspend fun invalidate(record: Profile3TokenRecord) {
            invalidated = true
        }
    }

    private class Backend(
        private val failedHost: String? = null,
        private val failedStatus: Int? = null,
        private val proxyBody: String? = null,
        private val publicBody: String = """{"jsonrpc":"2.0","id":1,"result":"0x2a"}"""
    ) : Interceptor {

        val sent: MutableList<HttpRequest> = Collections.synchronizedList(mutableListOf())

        override fun intercept(chain: Interceptor.Chain): HttpResponse {
            val request = chain.request()
            sent += request
            val fails = request.url.host == failedHost
            if (fails && failedStatus == null) throw IOException("Response lost")
            val status = if (fails) requireNotNull(failedStatus) else 200
            val body = when {
                status != 200 -> "{}"
                request.url.host == "infra.test" && proxyBody != null -> proxyBody
                else -> publicBody
            }
            return HttpResponse.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("test")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }
    }

    @Test(timeout = 5_000)
    fun `Ethereum read uses the proxy path and bearer`() {
        val backend = Backend()
        val proxy = createProxy()
        val service = createService(backend, proxy)

        assertEquals(BigInteger.valueOf(42), read(service).send().blockNumber)

        val sent = backend.sent.single()
        assertEquals("https://infra.test/v1/erpc/evm/1", sent.url.toString())
        assertEquals("Bearer test-bearer", sent.header("Authorization"))
        assertEquals("POST", sent.method)
    }

    @Test(timeout = 5_000)
    fun `proxy submission preserves the one shot body`() {
        val backend = Backend()
        val proxy = createProxy()
        val service = createService(backend, proxy)

        assertEquals("0x2a", submission(service).sendAsync().get(3, TimeUnit.SECONDS).transactionHash)

        assertEquals("infra.test", backend.sent.single().url.host)
        assertTrue(backend.sent.single().body!!.isOneShot())
        assertEquals("Bearer test-bearer", backend.sent.single().header("Authorization"))
    }

    @Test(timeout = 5_000)
    fun `sync read recovers on a public node after proxy transport failure`() {
        val backend = Backend(failedHost = "infra.test")
        val proxy = createProxy()
        val service = createService(backend, proxy)

        assertEquals(BigInteger.valueOf(42), read(service).send().blockNumber)

        assertEquals(listOf("infra.test", "public-a.test"), backend.sent.map { it.url.host })
        assertNull(backend.sent.last().header("Authorization"))
        assertFalse(proxy.available)
    }

    @Test(timeout = 5_000)
    fun `async read recovers on a public node after proxy HTTP failure`() {
        val backend = Backend(failedHost = "infra.test", failedStatus = 503)
        val proxy = createProxy()
        val service = createService(backend, proxy)

        assertEquals(BigInteger.valueOf(42), read(service).sendAsync().get(3, TimeUnit.SECONDS).blockNumber)

        assertEquals(listOf("infra.test", "public-a.test"), backend.sent.map { it.url.host })
        assertNull(backend.sent.last().header("Authorization"))
    }

    @Test(timeout = 5_000)
    fun `proxy upstream errors inside HTTP 200 fall back for block reads`() {
        listOf(-32005, -32014, -32015, -32016).forEach { code ->
            val backend = Backend(proxyBody = rpcError(code))
            val proxy = createProxy()
            val service = createService(backend, proxy)

            assertEquals(BigInteger.valueOf(42), read(service).send().blockNumber)
            assertEquals(listOf("infra.test", "public-a.test"), backend.sent.map { it.url.host })
            assertFalse(proxy.available)
            assertNull(backend.sent.last().header("Authorization"))
        }
    }

    @Test(timeout = 5_000)
    fun `internal RPC error on a block read does not trigger fallback or cooldown`() {
        val backend = Backend(proxyBody = rpcError(-32603))
        val proxy = createProxy()
        val service = createService(backend, proxy)

        val failure = runCatching { read(service).send() }.exceptionOrNull()

        assertTrue(failure is EvmRpcException)
        assertEquals("infra.test", backend.sent.single().url.host)
        assertTrue(proxy.available)
    }

    @Test(timeout = 5_000)
    fun `internal RPC error in a batch is returned without replaying the batch`() {
        val backend = Backend(proxyBody = "[${rpcError(-32603)}]")
        val proxy = createProxy()
        val service = createService(backend, proxy)
        val batch = BatchRequest(service)
        batch.add(read(service).apply { id = 1 })

        val failure = runCatching { service.sendBatchAsync(batch).get(3, TimeUnit.SECONDS) }.exceptionOrNull()

        assertTrue(failure is ExecutionException && failure.cause is EvmRpcException)
        assertEquals("infra.test", backend.sent.single().url.host)
        assertTrue(proxy.available)
    }

    @Test(timeout = 5_000)
    fun `a timeout in a batch item retries the read batch without the bearer`() {
        val success = """{"jsonrpc":"2.0","id":1,"result":"0x2a"}"""
        val second = """{"jsonrpc":"2.0","id":2,"result":"0x2b"}"""
        val backend = Backend(proxyBody = "[$second,${rpcError(-32015)}]", publicBody = "[$success,$second]")
        val proxy = createProxy()
        val service = createService(backend, proxy)
        val batch = BatchRequest(service)
        batch.add(read(service).apply { id = 1 })
        batch.add(read(service).apply { id = 2 })

        val result = service.sendBatchAsync(batch).get(3, TimeUnit.SECONDS)

        assertEquals(listOf("0x2a", "0x2b"), result.responses.map { it.result })
        assertEquals(listOf("infra.test", "public-a.test"), backend.sent.map { it.url.host })
        assertNull(backend.sent.last().header("Authorization"))
    }

    @Test(timeout = 5_000)
    fun `a WSS only Ethereum cache still routes mixed read batches over HTTPS`() {
        val cached = ChainNodeLocal(
            chainId = ChainIds.ETHEREUM,
            url = "wss://eth.drpc.org",
            name = "Ethereum",
            orderId = 0,
            source = ChainNodeLocal.Source.DEFAULT
        )
        val nodes = mapChainNodesFromLocal(
            chainId = ChainIds.ETHEREUM,
            chainSource = Chain.Source.DEFAULT,
            nodesLocal = listOf(cached),
            autoBalanceStrategy = Chain.Nodes.AutoBalanceStrategy.ROUND_ROBIN,
            nodeSelectionPreferences = null
        )
        val chain = mock(Chain::class.java).apply {
            whenever(id).thenReturn(ChainIds.ETHEREUM)
            whenever(source).thenReturn(Chain.Source.DEFAULT)
            whenever(this.nodes).thenReturn(nodes)
        }
        val success = """{"jsonrpc":"2.0","id":1,"result":"0x2a"}"""
        val second = """{"jsonrpc":"2.0","id":2,"result":"0x2b"}"""
        val backend = Backend(proxyBody = "[$second,${rpcError(-32015)}]", publicBody = "[$success,$second]")
        val client = OkHttpClient.Builder().addInterceptor(backend).build()
        val secrets = ConnectionSecrets(emptyMap())
        val strategy = NodeSelectionStrategyProvider(secrets)
        val proxy = createProxy()
        val factory = Web3ApiFactory(httpClient = client, strategyProvider = strategy, evmRpcProxy = proxy)
        val pool = Web3ApiPool(factory)
        try {
            val api = requireNotNull(pool.setupHttpsApi(chain))
            val batch = api.newBatch()
            batch.add(api.ethBlockNumber().apply { id = 1 })
            batch.add(api.ethBlockNumber().apply { id = 2 })

            val result = batch.sendAsync().get(3, TimeUnit.SECONDS)

            assertEquals(listOf("0x2a", "0x2b"), result.responses.map { it.result })
            assertEquals(listOf("infra.test", ETHEREUM_PUBLIC_RPC_URL.toHttpUrl().host), backend.sent.map { it.url.host })
            assertNull(backend.sent.last().header("Authorization"))
        } finally {
            pool.removeApis(chain.id)
        }
    }

    @Test(timeout = 5_000)
    fun `contract reverts and rejected submissions are never retried on a public node`() {
        listOf(3, -32000, -32603).forEach { code ->
            val backend = Backend(proxyBody = rpcError(code))
            val proxy = createProxy()
            val service = createService(backend, proxy)
            val call = Request<String, EthBlockNumber>("eth_call", emptyList(), service, EthBlockNumber::class.java)
            val failure = runCatching { call.send() }.exceptionOrNull()
            assertTrue(failure is EvmRpcException)
            assertEquals("infra.test", backend.sent.single().url.host)
        }

        val backend = Backend(proxyBody = rpcError(-32000))
        val proxy = createProxy()
        val service = createService(backend, proxy)
        val failure = runCatching { submission(service).send() }.exceptionOrNull()
        assertTrue(failure is EvmRpcException)
        assertEquals("infra.test", backend.sent.single().url.host)
    }

    @Test(timeout = 5_000)
    fun `a submission refused by the proxy sends the same bytes to a public node once`() {
        val refusals = listOf(-32005, -32014, -32015, -32016).map { Backend(proxyBody = rpcError(it)) } +
            listOf(401, 429).map { Backend(failedHost = "infra.test", failedStatus = it) }
        for (backend in refusals) {
            for (async in listOf(false, true)) {
                backend.sent.clear()
                val service = createService(backend, createProxy())
                val request = submission(service)
                val response = if (async) request.sendAsync().get(3, TimeUnit.SECONDS) else request.send()

                assertEquals("0x2a", response.transactionHash)
                assertEquals(listOf("infra.test", "public-a.test"), backend.sent.map { it.url.host })
                val (first, second) = backend.sent.map { sent -> Buffer().also { requireNotNull(sent.body).writeTo(it) }.readUtf8() }
                assertEquals(first, second)
                assertNull(backend.sent.last().header("Authorization"))
            }
        }
    }

    @Test(timeout = 5_000)
    fun `a public rejection is definitive only when the proxy could not forward the submission`() {
        val rejection = """{"jsonrpc":"2.0","id":1,"error":{"code":-32000,"message":"insufficient funds"}}"""
        val unauthorized = Backend(failedHost = "infra.test", failedStatus = 401, publicBody = rejection)
        val timedOut = Backend(proxyBody = rpcError(-32015), publicBody = rejection)

        fun failureOf(backend: Backend): Throwable? {
            val request = submission(createService(backend, createProxy()))
            return runCatching { request.sendAsync().get(3, TimeUnit.SECONDS) }.exceptionOrNull()?.cause
        }

        assertTrue(requireNotNull(failureOf(unauthorized)?.message).contains("insufficient funds"))
        assertFalse(requireNotNull(failureOf(timedOut)?.message).contains("insufficient funds"))
    }

    @Test(timeout = 5_000)
    fun `an unavailable proxy never replays a submission`() {
        val backend = Backend(failedHost = "infra.test", failedStatus = 503)
        val service = createService(backend, createProxy())

        assertTrue(runCatching { submission(service).send() }.isFailure)
        assertEquals("infra.test", backend.sent.single().url.host)
    }

    private fun rpcError(code: Int) = """{"jsonrpc":"2.0","id":1,"error":{"code":$code,"message":"RPC error"}}"""

    @Test(timeout = 5_000)
    fun `a lost proxy submission response is not replayed and later reads use public nodes`() {
        val backend = Backend(failedHost = "infra.test")
        val proxy = createProxy()
        val service = createService(backend, proxy)

        val failure = runCatching { submission(service).sendAsync().get(3, TimeUnit.SECONDS) }.exceptionOrNull()

        assertTrue(failure is ExecutionException && failure.cause is IOException)
        assertEquals(1, backend.sent.size)
        assertEquals(BigInteger.valueOf(42), read(service).send().blockNumber)
        assertEquals(listOf("infra.test", "public-a.test"), backend.sent.map { it.url.host })
        assertNull(backend.sent.last().header("Authorization"))
    }

    @Test(timeout = 5_000)
    fun `unsupported or refused bootstrap sends the submission once directly`() {
        val failures = listOf(
            AttestationUnsupportedException("Play unavailable"),
            AttestationRefusedException(status = 403, code = "device_not_trusted", message = "Refused")
        )
        failures.forEach { failure ->
            val backend = Backend()
            val proxy = createProxy(failure)
            val service = createService(backend, proxy)

            assertEquals("0x2a", submission(service).sendAsync().get(3, TimeUnit.SECONDS).transactionHash)

            val sent = backend.sent.single()
            assertEquals("public-a.test", sent.url.host)
            assertNull(sent.header("Authorization"))
            assertTrue(sent.body!!.isOneShot())
        }
    }

    @Test(timeout = 5_000)
    fun `sync public read rotates the URL after a node fails`() {
        val backend = Backend(failedHost = "public-a.test")
        val service = createService(backend, proxy = null)

        assertEquals(BigInteger.valueOf(42), read(service).send().blockNumber)

        assertEquals(listOf("public-a.test", "public-b.test"), backend.sent.map { it.url.host })
        backend.sent.forEach { assertNull(it.header("Authorization")) }
    }

    @Test(timeout = 5_000)
    fun `proxy failure keeps the first public node and a failed public node rotates`() {
        val backend = Backend(failedHost = "public-a.test")
        val hosts = Collections.synchronizedList(mutableListOf<String>())
        val network = Interceptor { chain ->
            val request = chain.request()
            hosts += request.url.host
            if (request.url.host == "infra.test") throw IOException("Proxy unreachable")
            backend.intercept(chain)
        }
        val service = createService(network, createProxy())

        assertEquals(BigInteger.valueOf(42), read(service).sendAsync().get(3, TimeUnit.SECONDS).blockNumber)
        assertEquals(BigInteger.valueOf(42), read(service).send().blockNumber)

        assertEquals(listOf("infra.test", "public-a.test", "public-b.test", "public-b.test"), hosts)
        backend.sent.forEach { assertNull(it.header("Authorization")) }
    }

    @Test(timeout = 5_000)
    fun `reads refused by every node stop after the proxy and all public nodes`() {
        val hosts = Collections.synchronizedList(mutableListOf<String>())
        val network = Interceptor { chain ->
            val request = chain.request()
            hosts += request.url.host
            Backend(failedHost = request.url.host, failedStatus = 403).intercept(chain)
        }
        val service = createService(network, createProxy())
        val future = read(service).sendAsync()

        try {
            val failure = runCatching { future.get(3, TimeUnit.SECONDS) }.exceptionOrNull()
            assertTrue(failure is ExecutionException && failure.cause is ClientConnectionException)
            assertEquals(listOf("infra.test", "public-a.test", "public-b.test"), hosts)
        } finally {
            future.cancel(true)
        }
    }

    @Test(timeout = 5_000)
    fun `custom HTTP nodes bypass the proxy for reads and submissions`() {
        val backend = Backend()
        val service = createService(backend, createProxy())
        val custom = Chain.Node(
            chainId = ChainIds.ETHEREUM,
            unformattedUrl = "https://custom.test",
            name = "Custom",
            orderId = 0,
            isCustom = true
        )
        val nodes = Chain.Nodes(
            autoBalanceStrategy = Chain.Nodes.AutoBalanceStrategy.ROUND_ROBIN,
            wssNodeSelectionStrategy = Chain.Nodes.NodeSelectionStrategy.AutoBalance,
            nodes = listOf(custom)
        )
        service.updateNodes(nodes)

        read(service).send()
        submission(service).sendAsync().get(3, TimeUnit.SECONDS)

        assertEquals(listOf("custom.test", "custom.test"), backend.sent.map { it.url.host })
        backend.sent.forEach { assertNull(it.header("Authorization")) }
    }

    @Test(timeout = 5_000)
    fun `a pending balance read recovers when connectivity returns after all nodes failed`() {
        val attempts = AtomicInteger()
        val backend = Backend()
        val offline = Interceptor { chain ->
            if (attempts.incrementAndGet() <= 2) throw IOException("Offline")
            backend.intercept(chain)
        }
        val service = createService(offline, proxy = null)

        val result = read(service).sendAsync().get(4, TimeUnit.SECONDS)

        assertEquals(BigInteger.valueOf(42), result.blockNumber)
        assertEquals(3, attempts.get())
    }

    @Test(timeout = 5_000)
    fun `a pending balance read recovers after every node was rate limited or unavailable`() {
        for (status in listOf(429, 503)) {
            val attempts = AtomicInteger()
            val backend = Backend()
            val failing = Backend(failedHost = "public-a.test", failedStatus = status)
            val failingOther = Backend(failedHost = "public-b.test", failedStatus = status)
            val limited = Interceptor { chain ->
                when (attempts.incrementAndGet()) {
                    1 -> failing.intercept(chain)
                    2 -> failingOther.intercept(chain)
                    else -> backend.intercept(chain)
                }
            }

            val result = read(createService(limited, proxy = null)).sendAsync().get(2, TimeUnit.SECONDS)
            assertEquals(BigInteger.valueOf(42), result.blockNumber)
            assertEquals(3, attempts.get())
        }
    }

    @Test(timeout = 5_000)
    fun `authorization timeout sends the next read directly without a second bootstrap`() {
        val backend = Backend()
        val attempts = AtomicInteger()
        val urls = InfrastructureUrls {
            attempts.incrementAndGet()
            "https://infra.test".toHttpUrl()
        }
        val timeout = SocketTimeoutException("Authorization timeout")
        val proxy = createProxy(failure = timeout, urls = urls)
        val service = createService(backend, proxy)

        repeat(2) {
            assertEquals(BigInteger.valueOf(42), read(service).send().blockNumber)
        }

        assertEquals(1, attempts.get())
        assertEquals(listOf("public-a.test", "public-a.test"), backend.sent.map { it.url.host })
        backend.sent.forEach { assertNull(it.header("Authorization")) }
    }

    @Test(timeout = 5_000)
    fun `cancelling a proxy call prevents direct fallback`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val dispatcher = Dispatcher().apply { idleCallback = Runnable { finished.countDown() } }
        val attempts = AtomicInteger()
        val backend = Interceptor {
            attempts.incrementAndGet()
            started.countDown()
            release.await(3, TimeUnit.SECONDS)
            throw IOException("Disconnected")
        }
        val proxy = createProxy()
        val service = createService(backend, proxy, dispatcher)
        val result = read(service).sendAsync()
        assertTrue(started.await(2, TimeUnit.SECONDS))
        result.cancel(true)
        release.countDown()

        assertTrue(finished.await(2, TimeUnit.SECONDS))
        assertTrue(result.isCancelled)
        assertTrue(proxy.available)
        assertEquals(1, attempts.get())
    }

    @Test(timeout = 5_000)
    fun `async batch rejects signed submissions before network use`() {
        val backend = Backend()
        val proxy = createProxy()
        val service = createService(backend, proxy)
        val batch = BatchRequest(service)
        batch.add(submission(service))

        val failure = runCatching { service.sendBatchAsync(batch).get(3, TimeUnit.SECONDS) }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException || failure is ExecutionException && failure.cause is IllegalArgumentException)
        assertTrue(backend.sent.isEmpty())
    }

    @Test(timeout = 5_000)
    fun `timeout renewing a rejected bearer still allows a public read`() {
        val backend = Backend()
        val denial = Interceptor { chain ->
            val response = backend.intercept(chain)
            if (chain.request().url.host != "infra.test") return@Interceptor response
            response.close()
            val json = "application/json".toMediaType()
            val body = """{"error":{"code":"invalid_token"}}"""
            response.newBuilder()
                .code(401)
                .header("Content-Type", json.toString())
                .header("WWW-Authenticate", "Bearer error=\"invalid_token\"")
                .body(body.toResponseBody(json))
                .build()
        }
        val proxy = createProxy(timeoutOnRenewal = true)
        val service = createService(denial, proxy)

        assertEquals(BigInteger.valueOf(42), read(service).sendAsync().get(3, TimeUnit.SECONDS).blockNumber)
        assertEquals(listOf("infra.test", "public-a.test"), backend.sent.map { it.url.host })
        assertNull(backend.sent.last().header("Authorization"))
    }

    private fun createProxy(
        failure: IOException? = null,
        timeoutOnRenewal: Boolean = false,
        urls: InfrastructureUrls = InfrastructureUrls { "https://infra.test".toHttpUrl() }
    ): EvmRpcProxy {
        val clock = TokenClock()
        val random = Profile3TokenRandom { 0.0 }
        val tokenRecordFactory = Profile3TokenRecordFactory(clock = clock, random = random)
        val provider = TokenProvider(tokenRecordFactory = tokenRecordFactory, failure = failure, timeoutOnRenewal = timeoutOnRenewal)
        val gson = Gson()
        val authenticator = Profile3Authenticator(provider = provider, gson = gson)
        return EvmRpcProxy(infrastructureUrls = urls, profile3Authenticator = authenticator)
    }

    private fun createService(backend: Interceptor, proxy: EvmRpcProxy?, dispatcher: Dispatcher = Dispatcher()): BalancingHttpWeb3jService {
        val client = OkHttpClient.Builder().dispatcher(dispatcher).addInterceptor(backend).build()
        val nodes = Chain.Nodes(
            autoBalanceStrategy = Chain.Nodes.AutoBalanceStrategy.ROUND_ROBIN,
            wssNodeSelectionStrategy = Chain.Nodes.NodeSelectionStrategy.AutoBalance,
            nodes = listOf("a", "b").mapIndexed { index, name ->
                Chain.Node(
                    chainId = "eip155:1",
                    unformattedUrl = "https://public-$name.test",
                    name = name,
                    orderId = index,
                    isCustom = false
                )
            }
        )
        val secrets = ConnectionSecrets(emptyMap())
        val strategy = NodeSelectionStrategyProvider(secrets)
        return BalancingHttpWeb3jService(initialNodes = nodes, httpClient = client, strategyProvider = strategy, proxy = proxy)
    }

    private fun read(service: BalancingHttpWeb3jService): Request<String, EthBlockNumber> {
        return Request("eth_blockNumber", emptyList(), service, EthBlockNumber::class.java)
    }

    private fun submission(service: BalancingHttpWeb3jService): Request<String, EthSendTransaction> {
        return Request("eth_sendRawTransaction", listOf("0x0102"), service, EthSendTransaction::class.java)
    }
}
