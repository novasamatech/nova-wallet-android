package io.novafoundation.nova.runtime.ethereum

import io.novafoundation.nova.core.ethereum.Web3Api
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain.Nodes.AutoBalanceStrategy
import io.novafoundation.nova.runtime.multiNetwork.connection.ConnectionSecrets
import io.novafoundation.nova.runtime.multiNetwork.connection.autobalance.strategy.NodeSelectionStrategyProvider
import io.novafoundation.nova.test_shared.whenever
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.web3j.protocol.core.Request
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

private const val FIRST_URL = "https://first.invalid/"

private const val EMPTY_RESULT = """{"jsonrpc":"2.0","id":1,"result":null}"""

class FirstNodeWeb3ApiTest {

    private val requestedUrls = CopyOnWriteArrayList<String>()

    private var failuresLeft = 0

    private var responseBody = EMPTY_RESULT

    private val httpClient = OkHttpClient.Builder().addInterceptor { interceptorChain ->
        val request = interceptorChain.request()
        requestedUrls += request.url.toString()
        if (failuresLeft-- > 0) throw IOException("node is down")

        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(responseBody.toResponseBody())
            .build()
    }.build()

    private val strategyProvider = NodeSelectionStrategyProvider(ConnectionSecrets(mapOf("KNOWN_KEY" to "secret")))

    private val factory = Web3ApiFactory(httpClient = httpClient, strategyProvider = strategyProvider)

    @Test
    fun `asks the first configured node even when the chain shuffles its nodes`() {
        val chain = chain(FIRST_URL, "https://second.invalid/", "https://third.invalid/", strategy = AutoBalanceStrategy.UNIFORM)

        repeat(20) { requestReceipt(chain) }

        assertEquals(List(20) { FIRST_URL }, requestedUrls)
    }

    @Test
    fun `retries the first node instead of switching to the next one`() {
        failuresLeft = 1

        requestReceipt(chain(FIRST_URL, "https://second.invalid/"))

        assertEquals(listOf(FIRST_URL, FIRST_URL), requestedUrls)
    }

    @Test
    fun `a first node without HTTPS is not replaced by the next one`() {
        assertNull(factory.createHttpsForFirstNode(chain("wss://first.invalid/", "https://second.invalid/")))
    }

    @Test
    fun `a first node with an unknown secret is not replaced by the next one`() {
        assertNull(factory.createHttpsForFirstNode(chain("https://first.invalid/{UNKNOWN_KEY}", "https://second.invalid/")))
    }

    @Test
    fun `known secrets are applied to the first node url`() {
        requestReceipt(chain("https://first.invalid/{KNOWN_KEY}"))

        assertEquals(listOf("https://first.invalid/secret"), requestedUrls)
    }

    @Test
    fun `nodes added by the user are never the first configured node`() {
        val customNode = node("https://custom.invalid/", orderId = 0, isCustom = true)

        assertNull(factory.createHttpsForFirstNode(chain(listOf(customNode))))

        requestReceipt(chain(listOf(customNode, node(FIRST_URL, orderId = 1))))
        assertEquals(listOf(FIRST_URL), requestedUrls)
    }

    @Test
    fun `a chain without nodes has no first node`() {
        assertNull(factory.createHttpsForFirstNode(chain(emptyList())))
    }

    @Test
    fun `only an explicit null is an empty receipt`() = assertOnlyExplicitNullIsEmpty { ethGetTransactionReceipt("0x1234") }

    @Test
    fun `only an explicit null is an empty OP Stack receipt`() = assertOnlyExplicitNullIsEmpty { opStackReceipt("0x1234") }

    @Test
    fun `only an explicit null is an empty transaction`() = assertOnlyExplicitNullIsEmpty { ethGetTransactionByHash("0x1234") }

    private fun assertOnlyExplicitNullIsEmpty(createRequest: Web3Api.() -> Request<*, *>) {
        val api = requireNotNull(factory.createHttpsForFirstNode(chain(FIRST_URL)))
        val answersWithoutResult = listOf(
            """{"jsonrpc":"2.0","id":1}""",
            """{"jsonrpc":"2.0","id":1,"message":"rate limited"}""",
            """{"jsonrpc":"2.0","id":1,"error":null}""",
            """{"message":"rate limited"}""",
            """{"result":null}"""
        )

        for (answer in answersWithoutResult) {
            responseBody = answer
            val read = runCatching { api.createRequest().sendAsync().get(5, TimeUnit.SECONDS) }
            assertTrue("$answer must not be read as an empty result", read.exceptionOrNull()?.cause is EvmRpcException)
        }

        responseBody = EMPTY_RESULT
        assertNull(api.createRequest().sendAsync().get(5, TimeUnit.SECONDS).result)
    }

    private fun requestReceipt(chain: Chain) {
        val api = requireNotNull(factory.createHttpsForFirstNode(chain))
        api.ethGetTransactionReceipt("0x1234").sendAsync().get(5, TimeUnit.SECONDS)
    }

    private fun chain(vararg urls: String, strategy: AutoBalanceStrategy = AutoBalanceStrategy.ROUND_ROBIN): Chain {
        return chain(urls.mapIndexed { index, url -> node(url, orderId = index) }, strategy)
    }

    private fun chain(nodes: List<Chain.Node>, strategy: AutoBalanceStrategy = AutoBalanceStrategy.ROUND_ROBIN): Chain {
        val chainNodes = Chain.Nodes(
            autoBalanceStrategy = strategy,
            wssNodeSelectionStrategy = Chain.Nodes.NodeSelectionStrategy.AutoBalance,
            nodes = nodes
        )
        return mock(Chain::class.java).also { whenever(it.nodes).thenReturn(chainNodes) }
    }

    private fun node(url: String, orderId: Int, isCustom: Boolean = false) = Chain.Node(
        chainId = "1",
        unformattedUrl = url,
        name = url,
        orderId = orderId,
        isCustom = isCustom
    )
}
