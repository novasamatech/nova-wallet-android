package io.novafoundation.nova.runtime.ethereum

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.neovisionaries.ws.client.WebSocket
import com.neovisionaries.ws.client.WebSocketFactory
import com.neovisionaries.ws.client.WebSocketListener
import io.novafoundation.nova.common.data.network.rpc.SocketServiceFactory
import io.novafoundation.nova.infrastructure.InfrastructureUrls
import io.novafoundation.nova.infrastructure.attestation.AttestationUnsupportedException
import io.novafoundation.nova.infrastructure.attestation.profile3.Profile3AccessTokenProvider
import io.novafoundation.nova.infrastructure.attestation.profile3.Profile3Authenticator
import io.novafoundation.nova.infrastructure.attestation.profile3.Profile3TokenRecord
import io.novafoundation.nova.infrastructure.attestation.profile3.Profile3TokenScope
import io.novafoundation.nova.runtime.ext.ChainIds
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.connection.ChainConnection
import io.novafoundation.nova.runtime.multiNetwork.connection.ChainConnection.ExternalRequirement
import io.novafoundation.nova.runtime.multiNetwork.connection.ConnectionSecrets
import io.novafoundation.nova.runtime.multiNetwork.connection.autobalance.NodeAutobalancer
import io.novafoundation.nova.runtime.multiNetwork.connection.autobalance.strategy.NodeSelectionStrategyProvider
import io.novafoundation.nova.runtime.multiNetwork.connection.node.healthState.EvmRpcNodeHealthStateTester
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.whenever
import io.novasama.substrate_sdk_android.wsrpc.SocketService
import io.novasama.substrate_sdk_android.wsrpc.interceptor.WebSocketResponseInterceptor.ResponseDelivery
import io.novasama.substrate_sdk_android.wsrpc.logging.Logger
import io.novasama.substrate_sdk_android.wsrpc.recovery.Reconnector
import io.novasama.substrate_sdk_android.wsrpc.request.RequestExecutor
import io.novasama.substrate_sdk_android.wsrpc.request.base.RpcRequest
import io.novasama.substrate_sdk_android.wsrpc.request.runtime.RuntimeRequest
import io.novasama.substrate_sdk_android.wsrpc.response.RpcError
import io.novasama.substrate_sdk_android.wsrpc.response.RpcResponse
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.java_websocket.WebSocket as ServerSocketConnection
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify

@OptIn(ExperimentalCoroutinesApi::class)
class EvmRpcWebSocketFactoryTest {

    private val endpoint = "https://infra.test/v1/erpc/evm/1".toHttpUrl()

    private val proxyUrl = "wss://infra.test/v1/erpc/evm/1"

    private val directUrl = "wss://public.test"

    private val provider = mock(Profile3AccessTokenProvider::class.java)

    private val gson = Gson()

    private val authenticator = Profile3Authenticator(provider = provider, gson = gson)

    private val urls = InfrastructureUrls { "https://infra.test/".toHttpUrl() }

    private val proxy = EvmRpcProxy(infrastructureUrls = urls, profile3Authenticator = authenticator)

    private val webSocketFactory = mock(WebSocketFactory::class.java)

    private val socketServiceFactory = mock(SocketServiceFactory::class.java).apply {
        whenever(this.webSocketFactory).thenReturn(this@EvmRpcWebSocketFactoryTest.webSocketFactory)
    }

    private val factory = EvmRpcWebSocketFactory(socketServiceFactory = socketServiceFactory, evmRpcProxy = proxy, profile3Authenticator = authenticator)

    private val socketService = mock(SocketService::class.java)

    private val requirements = MutableStateFlow(ExternalRequirement.ALLOWED)

    @Test
    fun `only built in Ethereum can use the deployed proxy`() {
        assertTrue(chain().supportsRpcProxy())
        assertFalse(chain(id = ChainIds.BASE).supportsRpcProxy())
        assertFalse(chain(id = ChainIds.BASE_SEPOLIA).supportsRpcProxy())
        assertFalse(chain(source = Chain.Source.CUSTOM).supportsRpcProxy())
    }

    @Test(timeout = 10_000)
    fun `SDK sends the bearer only to the proxy and falls back after a 401 handshake`() = runBlocking {
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 3_000
            val record = token("test-token")
            withLoopback(
                port = server.localPort,
                record = record
            ) {
                server.accept().use { proxySocket ->
                    val request = proxySocket.readHandshake()
                    assertTrue(request.first().startsWith("GET /proxy "))
                    assertEquals(listOf("Authorization: Bearer test-token"), request.filter { it.startsWith("Authorization:", ignoreCase = true) })
                    val body = """{"error":{"code":"invalid_token"}}"""
                    val response = "HTTP/1.1 401 Unauthorized\r\nContent-Type: application/json\r\n" +
                        "WWW-Authenticate: Bearer error=\"invalid_token\"\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    proxySocket.getOutputStream().write(response.toByteArray())
                }
                server.accept().use { publicSocket ->
                    val request = publicSocket.readHandshake()
                    assertTrue(request.first().startsWith("GET /public "))
                    assertFalse(request.any { it.startsWith("Authorization:", ignoreCase = true) })
                    verify(provider).invalidate(record)
                }
            }
        }
    }

    @Test(timeout = 10_000)
    fun `manual Nova pauses SDK reconnect while a rejected token is being invalidated`() = runBlocking {
        val invalidating = CountDownLatch(1)
        val release = CountDownLatch(1)
        val record = token("rejected")
        whenever(provider.invalidate(record)).thenAnswer {
            invalidating.countDown()
            release.await(3, TimeUnit.SECONDS)
            Unit
        }
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 3_000
            withLoopback(
                port = server.localPort,
                record = record,
                initialChain = manualNova()
            ) {
                try {
                    server.accept().use { socket ->
                        assertTrue(socket.readHandshake().contains("Authorization: Bearer rejected"))
                        val body = """{"error":{"code":"invalid_token"}}"""
                        val response = "HTTP/1.1 401 Unauthorized\r\nContent-Type: application/json\r\n" +
                            "WWW-Authenticate: Bearer error=\"invalid_token\"\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                        socket.getOutputStream().write(response.toByteArray())
                    }
                    assertTrue(invalidating.await(3, TimeUnit.SECONDS))
                    server.soTimeout = 800
                    val reconnect = runCatching { server.accept().use { it.readHandshake() } }
                    assertTrue(reconnect.exceptionOrNull() is SocketTimeoutException)
                    verify(webSocketFactory, times(1)).createSocket(proxyUrl)
                } finally {
                    release.countDown()
                }
            }
        }
    }

    @Test(timeout = 10_000)
    fun `SDK restores an active Ethereum subscription on a public socket after proxy disconnect`() = runBlocking {
        val ready = CompletableFuture<Int>()
        val headers = LinkedBlockingQueue<String>()
        val address = InetSocketAddress("127.0.0.1", 0)
        val server = object : WebSocketServer(address, 1) {
            override fun onStart() {
                ready.complete(port)
            }

            override fun onOpen(connection: ServerSocketConnection, request: ClientHandshake) {
                headers.add(request.getFieldValue("Authorization"))
            }

            override fun onMessage(connection: ServerSocketConnection, message: String) {
                val request = gson.fromJson(message, JsonObject::class.java)
                if (request["method"].asString != "eth_subscribe") return

                val id = request["id"].asInt
                val subscription = if (connection.resourceDescriptor == "/proxy") "0x01" else "0x02"
                connection.send("""{"jsonrpc":"2.0","id":$id,"result":"$subscription"}""")
                connection.send("""{"jsonrpc":"2.0","method":"eth_subscription","params":{"subscription":"$subscription","result":{"number":"0x2a"}}}""")
            }

            override fun onError(connection: ServerSocketConnection?, error: Exception) {
                ready.completeExceptionally(error)
            }

            override fun onClose(connection: ServerSocketConnection, code: Int, reason: String, remote: Boolean) = Unit
        }

        server.start()
        try {
            val record = token("test-token")
            withLoopback(
                port = ready.get(3, TimeUnit.SECONDS),
                record = record
            ) { service ->
                val changes = LinkedBlockingQueue<String>()
                val request = RuntimeRequest(method = "eth_subscribe", params = listOf("newHeads"))
                val subscription = service.subscribeAsObservable(RpcRequest.Rpc2(request), "eth_unsubscribe")
                    .doOnNext { changes.add(it.subscriptionId) }
                    .test()
                try {
                    assertEquals("0x01", changes.poll(3, TimeUnit.SECONDS))
                    server.connections.single().close()
                    assertEquals("0x02", changes.poll(3, TimeUnit.SECONDS))
                    subscription.assertNoErrors()
                    assertEquals(listOf("Bearer test-token", ""), headers.toList())
                } finally {
                    subscription.dispose()
                }
            }
        } finally {
            server.stop(1_000)
        }
    }

    @Test
    fun `Nova latency comes from an authenticated balance read on its own socket`() = runBlocking<Unit> {
        val ready = CompletableFuture<Int>()
        val header = CompletableFuture<String>()
        val method = CompletableFuture<String>()
        val address = InetSocketAddress("127.0.0.1", 0)
        val server = object : WebSocketServer(address, 1) {
            override fun onStart() {
                ready.complete(port)
            }

            override fun onOpen(connection: ServerSocketConnection, request: ClientHandshake) {
                header.complete(request.getFieldValue("Authorization"))
            }

            override fun onMessage(connection: ServerSocketConnection, message: String) {
                val request = gson.fromJson(message, JsonObject::class.java)
                method.complete(request["method"].asString)
                val id = request["id"].asInt
                connection.send("""{"jsonrpc":"2.0","id":$id,"result":"0x0"}""")
            }

            override fun onError(connection: ServerSocketConnection?, error: Exception) {
                ready.completeExceptionally(error)
            }

            override fun onClose(connection: ServerSocketConnection, code: Int, reason: String, remote: Boolean) = Unit
        }

        val executor = Executors.newSingleThreadScheduledExecutor()
        server.start()
        try {
            val port = ready.get(3, TimeUnit.SECONDS)
            val sockets = WebSocketFactory()
            val logger = mock(Logger::class.java)
            val services = SocketServiceFactory(
                gson = gson,
                logger = logger,
                webSocketFactory = webSocketFactory,
                reconnector = { Reconnector(executor = executor) },
                requestExecutor = { RequestExecutor(executor) }
            )
            val socketFactory = EvmRpcWebSocketFactory(socketServiceFactory = services, evmRpcProxy = proxy, profile3Authenticator = authenticator)
            val secrets = ConnectionSecrets(emptyMap())
            val strategy = NodeSelectionStrategyProvider(secrets)
            val client = OkHttpClient()
            val apiFactory = Web3ApiFactory(requestExecutorService = executor, httpClient = client, strategyProvider = strategy, evmRpcProxy = proxy)
            val record = token("probe")
            whenever(provider.token(endpoint)).thenReturn(record)
            whenever(webSocketFactory.createSocket(proxyUrl)).thenAnswer { sockets.createSocket("ws://127.0.0.1:$port") }
            val tester = EvmRpcNodeHealthStateTester(
                node = endpoint.toNovaNode(),
                connectionSecrets = secrets,
                web3ApiFactory = apiFactory,
                socketFactory = socketFactory
            )
            assertTrue(tester.testNodeHealthState().getOrThrow() >= 0L)
            assertEquals("Bearer probe", header.get(1, TimeUnit.SECONDS))
            assertEquals("eth_getBalance", method.get(1, TimeUnit.SECONDS))
            verify(webSocketFactory, never()).createSocket(directUrl)
        } finally {
            server.stop(1000)
            executor.shutdownNow()
        }
    }

    private suspend fun withLoopback(
        port: Int,
        record: Profile3TokenRecord,
        initialChain: Chain = chain(),
        check: suspend (SocketService) -> Unit
    ) {
        val loopback = "ws://127.0.0.1:$port"
        val sockets = WebSocketFactory()
        whenever(webSocketFactory.createSocket(proxyUrl)).thenAnswer { sockets.createSocket("$loopback/proxy") }
        whenever(webSocketFactory.createSocket(directUrl)).thenAnswer { sockets.createSocket("$loopback/public") }
        whenever(provider.token(endpoint)).thenReturn(record)

        val executor = Executors.newSingleThreadScheduledExecutor()
        val logger = mock(Logger::class.java)
        val reconnector = Reconnector(executor = executor)
        val requestExecutor = RequestExecutor(executor)
        val service = SocketService(
            jsonMapper = gson,
            logger = logger,
            webSocketFactory = factory,
            reconnector = reconnector,
            requestExecutor = requestExecutor
        )
        val secrets = ConnectionSecrets(emptyMap())
        val strategy = NodeSelectionStrategyProvider(secrets)
        val balancer = NodeAutobalancer(strategy)
        val connectionStrategy = EvmRpcConnectionStrategy(socketFactory = factory, socketService = service)
        val connection = ChainConnection(
            socketService = service,
            externalRequirementFlow = requirements,
            nodeAutobalancer = balancer,
            initialChain = initialChain,
            connectionStrategy = connectionStrategy
        )
        try {
            connection.setup()
            check(service)
        } finally {
            connection.finish()
            executor.shutdownNow()
        }
    }

    private fun Socket.readHandshake(): List<String> {
        soTimeout = 3_000
        val reader = getInputStream().bufferedReader()
        return generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
    }

    @Test
    fun `one handshake gets the bearer and disconnect falls back without reusing it`() = runTest {
        val record = token("first")
        whenever(provider.token(endpoint)).thenReturn(record)
        val socket = mock(WebSocket::class.java)
        val direct = mock(WebSocket::class.java)
        whenever(webSocketFactory.createSocket(proxyUrl)).thenReturn(socket)
        whenever(webSocketFactory.createSocket(directUrl)).thenReturn(direct)
        val connection = connection(chain())
        try {
            connection.setup()
            runCurrent()
            verify(socketService).start(directUrl, true)
            verify(socketService).switchUrl(proxyUrl)
            assertEquals(proxyUrl, connection.currentUrl.first()?.saturatedUrl)
            assertSame(socket, factory.createSocket(proxyUrl))
            verify(socket).addHeader("Authorization", "Bearer first")
            verify(provider).beforeNetwork(endpoint)
            val listener = ArgumentCaptor.forClass(WebSocketListener::class.java)
            verify(socket).addListener(listener.capture())
            listener.value.onConnected(socket, emptyMap())
            listener.value.onDisconnected(socket, null, null, true)
            assertSame(direct, factory.createSocket(proxyUrl))
            runCurrent()
            verify(socketService).switchUrl(directUrl)
            verify(direct, never()).addHeader(any(), any())
            assertEquals(directUrl, connection.currentUrl.first()?.saturatedUrl)
        } finally {
            connection.finish()
        }
    }

    @Test
    fun `all pending upstream timeouts are dropped until the proxy socket switches to public`() = runTest {
        val record = token("test-token")
        whenever(provider.token(endpoint)).thenReturn(record)
        val socket = mock(WebSocket::class.java)
        whenever(webSocketFactory.createSocket(proxyUrl)).thenReturn(socket)
        val connection = connection(chain())
        try {
            connection.setup()
            runCurrent()
            val listener = ArgumentCaptor.forClass(WebSocketListener::class.java)
            verify(socket).addListener(listener.capture())
            listener.value.onConnected(socket, emptyMap())
            val error = RpcError(code = -32015, message = "node timeout")
            val response = RpcResponse(jsonrpc = "2.0", result = null, id = 1, error = error)
            val secondResponse = RpcResponse(jsonrpc = "2.0", result = null, id = 2, error = error)
            assertEquals(ResponseDelivery.DROP, connection.onRpcResponseReceived(response))
            assertEquals(ResponseDelivery.DROP, connection.onRpcResponseReceived(secondResponse))
            runCurrent()
            verify(socketService).switchUrl(directUrl)
            assertEquals(ResponseDelivery.DELIVER_TO_SENDER, connection.onRpcResponseReceived(response))
        } finally {
            connection.finish()
        }
    }

    @Test
    fun `resume authorizes a fresh handshake and a stalled upgrade falls back`() = runTest {
        val first = token("first")
        val second = token("second")
        whenever(provider.token(endpoint)).thenReturn(first, second)
        val socket = mock(WebSocket::class.java)
        val nextSocket = mock(WebSocket::class.java)
        whenever(webSocketFactory.createSocket(proxyUrl)).thenReturn(socket, nextSocket)
        val connection = connection(chain())
        try {
            connection.setup()
            runCurrent()
            assertSame(socket, factory.createSocket(proxyUrl))
            requirements.value = ExternalRequirement.STOPPED
            runCurrent()
            verify(socketService).pause()
            verify(socketService, never()).switchUrl(directUrl)
            requirements.value = ExternalRequirement.ALLOWED
            runCurrent()
            assertSame(nextSocket, factory.createSocket(proxyUrl))
            verify(nextSocket).addHeader("Authorization", "Bearer second")
            verify(provider, times(2)).beforeNetwork(endpoint)
            advanceUntilIdle()
            verify(socketService).switchUrl(directUrl)
        } finally {
            connection.finish()
        }
    }

    @Test
    fun `manual selection while paused resumes directly without renewing the proxy session`() = runTest {
        val record = token("first")
        whenever(provider.token(endpoint)).thenReturn(record)
        val socket = mock(WebSocket::class.java)
        whenever(webSocketFactory.createSocket(proxyUrl)).thenReturn(socket)
        val connection = connection(chain())
        try {
            connection.setup()
            runCurrent()
            assertEquals(proxyUrl, connection.currentUrl.first()?.saturatedUrl)

            requirements.value = ExternalRequirement.STOPPED
            runCurrent()
            connection.updateChain(chain(manual = true))
            runCurrent()
            assertEquals(directUrl, connection.currentUrl.first()?.saturatedUrl)
            verify(socketService, never()).switchUrl(directUrl)

            requirements.value = ExternalRequirement.ALLOWED
            runCurrent()
            verify(socketService).switchUrl(directUrl)
            verify(provider, times(1)).token(endpoint)
        } finally {
            connection.finish()
        }
    }

    @Test
    fun `unavailable attestation still resumes public subscriptions`() = runTest {
        whenever(provider.token(endpoint)).thenAnswer { throw AttestationUnsupportedException("Unsupported") }
        val connection = connection(chain())
        try {
            connection.setup()
            runCurrent()
            verify(socketService).switchUrl(directUrl)
            verify(socketService).resume()
            verify(webSocketFactory, never()).createSocket(proxyUrl)
        } finally {
            connection.finish()
        }
    }

    @Test
    fun `switching to a manual node cancels pending proxy selection and bypasses attestation`() = runTest {
        val unavailableUrls = InfrastructureUrls { awaitCancellation() }
        val waitingProxy = EvmRpcProxy(infrastructureUrls = unavailableUrls, profile3Authenticator = authenticator)
        val waitingFactory = EvmRpcWebSocketFactory(
            socketServiceFactory = socketServiceFactory,
            evmRpcProxy = waitingProxy,
            profile3Authenticator = authenticator
        )
        val connection = connection(chain(), waitingFactory)
        try {
            connection.setup()
            runCurrent()
            verify(socketService, never()).resume()
            connection.updateChain(chain(manual = true))
            advanceUntilIdle()
            verify(socketService).switchUrl(directUrl)
            verify(socketService).resume()
            verify(provider, never()).token(any())
        } finally {
            connection.finish()
        }
    }

    @Test
    fun `manual Nova selection uses an authenticated socket and switching back uses the public node`() = runTest {
        val record = token("manual")
        whenever(provider.token(endpoint)).thenReturn(record)
        val socket = mock(WebSocket::class.java)
        whenever(webSocketFactory.createSocket(proxyUrl)).thenReturn(socket)
        val manual = manualNova()
        val connection = connection(manual)
        try {
            connection.setup()
            runCurrent()
            assertEquals(endpoint.toNovaNode(), connection.currentUrl.first()?.node)
            verify(socket).addHeader("Authorization", "Bearer manual")
            connection.updateChain(chain(manual = true))
            runCurrent()
            assertEquals(directUrl, connection.currentUrl.first()?.saturatedUrl)
            verify(provider).token(endpoint)
        } finally {
            connection.finish()
        }
    }

    @Test
    fun `manual Nova retries authorization without switching to a public node`() = runTest {
        val manual = manualNova()
        val record = token("recovered")
        whenever(provider.token(endpoint)).thenAnswer { throw AttestationUnsupportedException("Unavailable") }.thenReturn(record)
        val socket = mock(WebSocket::class.java)
        whenever(webSocketFactory.createSocket(proxyUrl)).thenReturn(socket)
        val connection = connection(manual)
        try {
            connection.setup()
            runCurrent()
            verify(socketService, never()).resume()
            advanceTimeBy(RPC_RECONNECT_DELAY_MILLIS)
            runCurrent()
            verify(socket).addHeader("Authorization", "Bearer recovered")
            verify(socketService).switchUrl(proxyUrl)
            verify(socketService, never()).switchUrl(directUrl)
            assertEquals(proxyUrl, connection.currentUrl.first()?.saturatedUrl)
        } finally {
            connection.finish()
        }
    }

    @Test
    fun `a missing infrastructure URL is retried while settings stay open`() = runTest {
        var attempts = 0
        val recoveringUrls = InfrastructureUrls { if (attempts++ == 0) null else endpoint }
        val recoveringProxy = EvmRpcProxy(infrastructureUrls = recoveringUrls, profile3Authenticator = authenticator)
        val results = recoveringProxy.nodeFlow().toList()
        assertTrue(results.first().isFailure)
        assertEquals(endpoint.toNovaNode(), results.last().getOrThrow())
    }

    private fun manualNova(): Chain {
        val manual = chain()
        val selection = Chain.Nodes.NodeSelectionStrategy.SelectedNode(proxyUrl)
        val nodes = manual.nodes.copy(wssNodeSelectionStrategy = selection)
        whenever(manual.nodes).thenReturn(nodes)
        return manual
    }

    private fun token(value: String): Profile3TokenRecord {
        val scope = Profile3TokenScope(origin = "https://infra.test", clientId = "test", generation = 1)
        return mock(Profile3TokenRecord::class.java).apply {
            whenever(this.scope).thenReturn(scope)
            whenever(accessToken).thenReturn(value)
        }
    }

    private fun chain(id: String = ChainIds.ETHEREUM, source: Chain.Source = Chain.Source.DEFAULT, manual: Boolean = false): Chain {
        val selection = if (manual) Chain.Nodes.NodeSelectionStrategy.SelectedNode(directUrl) else Chain.Nodes.NodeSelectionStrategy.AutoBalance
        val node = Chain.Node(chainId = id, unformattedUrl = directUrl, name = "Public", orderId = 0, isCustom = manual)
        val nodes = Chain.Nodes(
            autoBalanceStrategy = Chain.Nodes.AutoBalanceStrategy.ROUND_ROBIN,
            wssNodeSelectionStrategy = selection,
            nodes = listOf(node)
        )
        return mock(Chain::class.java).apply {
            whenever(this.id).thenReturn(id)
            whenever(this.source).thenReturn(source)
            whenever(this.nodes).thenReturn(nodes)
        }
    }

    private fun TestScope.connection(chain: Chain, socketFactory: EvmRpcWebSocketFactory = factory): ChainConnection {
        val secrets = ConnectionSecrets(emptyMap())
        val strategy = NodeSelectionStrategyProvider(secrets)
        val balancer = NodeAutobalancer(strategy)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val connectionStrategy = EvmRpcConnectionStrategy(socketFactory = socketFactory, socketService = socketService)
        return ChainConnection(
            socketService = socketService,
            externalRequirementFlow = requirements,
            nodeAutobalancer = balancer,
            initialChain = chain,
            dispatcher = dispatcher,
            connectionStrategy = connectionStrategy
        )
    }
}
