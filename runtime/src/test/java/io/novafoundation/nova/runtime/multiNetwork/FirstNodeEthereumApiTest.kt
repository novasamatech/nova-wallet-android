package io.novafoundation.nova.runtime.multiNetwork

import com.google.gson.Gson
import io.novafoundation.nova.core_db.dao.ChainDao
import io.novafoundation.nova.core_db.model.chain.ChainLocal
import io.novafoundation.nova.core_db.model.chain.ChainLocal.ConnectionStateLocal
import io.novafoundation.nova.core_db.model.chain.ChainNodeLocal
import io.novafoundation.nova.core_db.model.chain.JoinedChainInfo
import io.novafoundation.nova.runtime.ethereum.Web3ApiFactory
import io.novafoundation.nova.runtime.ext.isDisabled
import io.novafoundation.nova.runtime.multiNetwork.asset.EvmAssetsSyncService
import io.novafoundation.nova.runtime.multiNetwork.chain.ChainSyncService
import io.novafoundation.nova.runtime.multiNetwork.connection.ChainConnection
import io.novafoundation.nova.runtime.multiNetwork.connection.ConnectionPool
import io.novafoundation.nova.runtime.multiNetwork.connection.ConnectionSecrets
import io.novafoundation.nova.runtime.multiNetwork.connection.Web3ApiPool
import io.novafoundation.nova.runtime.multiNetwork.connection.autobalance.strategy.NodeSelectionStrategyProvider
import io.novafoundation.nova.runtime.multiNetwork.runtime.RuntimeProviderPool
import io.novafoundation.nova.runtime.multiNetwork.runtime.RuntimeSubscriptionPool
import io.novafoundation.nova.runtime.multiNetwork.runtime.RuntimeSyncService
import io.novafoundation.nova.runtime.multiNetwork.runtime.types.BaseTypeSynchronizer
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.whenever
import io.novasama.substrate_sdk_android.wsrpc.SocketService
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

private const val CHAIN_ID = "eip155:1"

class FirstNodeEthereumApiTest {

    private val requestedUrls = CopyOnWriteArrayList<String>()

    private val httpClient = OkHttpClient.Builder().addInterceptor { interceptorChain ->
        requestedUrls += interceptorChain.request().url.toString()

        Response.Builder()
            .request(interceptorChain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body("""{"jsonrpc":"2.0","id":1,"result":null}""".toResponseBody())
            .build()
    }.build()

    private val web3ApiFactory = Web3ApiFactory(
        httpClient = httpClient,
        strategyProvider = NodeSelectionStrategyProvider(ConnectionSecrets(emptyMap()))
    )

    private val storedChains = MutableStateFlow(listOf(chain(ConnectionStateLocal.LIGHT_SYNC, "https://old.invalid/", "https://second.invalid/")))

    private val chainDao = mock(ChainDao::class.java).also { whenever(it.joinChainInfoFlow()).thenReturn(storedChains) }

    private val connection = mock(ChainConnection::class.java).also {
        whenever(it.socketService).thenReturn(mock(SocketService::class.java))
    }

    private val connectionPool = mock(ConnectionPool::class.java).also {
        runBlocking { whenever(it.setupConnection(any())).thenReturn(connection) }
    }

    private val chainRegistry = ChainRegistry(
        runtimeProviderPool = mock(RuntimeProviderPool::class.java),
        connectionPool = connectionPool,
        runtimeSubscriptionPool = mock(RuntimeSubscriptionPool::class.java),
        chainDao = chainDao,
        chainSyncService = mock(ChainSyncService::class.java),
        evmAssetsSyncService = mock(EvmAssetsSyncService::class.java),
        baseTypeSynchronizer = mock(BaseTypeSynchronizer::class.java),
        runtimeSyncService = mock(RuntimeSyncService::class.java),
        web3ApiPool = Web3ApiPool(web3ApiFactory),
        gson = Gson()
    )

    @After
    fun tearDown() {
        chainRegistry.cancel()
    }

    @Test
    fun `uses the first node of the current chain config`() = runBlocking {
        requestReceipt()

        val newFirstUrl = "https://new.invalid/"
        storedChains.value = listOf(chain(ConnectionStateLocal.LIGHT_SYNC, newFirstUrl, "https://old.invalid/"))
        chainRegistry.chainsById.first { it.getValue(CHAIN_ID).nodes.nodes.first().unformattedUrl == newFirstUrl }
        requestReceipt()

        assertEquals(listOf("https://old.invalid/", newFirstUrl), requestedUrls)
    }

    @Test
    fun `a disabled chain has no first node api`() = runBlocking {
        storedChains.value = listOf(chain(ConnectionStateLocal.DISABLED, "https://old.invalid/"))
        chainRegistry.chainsById.first { it.getValue(CHAIN_ID).connectionState.isDisabled }

        assertNull(chainRegistry.getFirstNodeEthereumApi(CHAIN_ID))
    }

    private suspend fun requestReceipt() {
        val api = requireNotNull(chainRegistry.getFirstNodeEthereumApi(CHAIN_ID))
        api.ethGetTransactionReceipt("0x1234").sendAsync().get(5, TimeUnit.SECONDS)
    }

    private fun chain(connectionState: ConnectionStateLocal, vararg nodeUrls: String) = JoinedChainInfo(
        chain = ChainLocal(
            id = CHAIN_ID,
            parentId = null,
            name = "Ethereum",
            icon = ChainLocal.EMPTY_CHAIN_ICON,
            types = null,
            prefix = 1,
            legacyPrefix = null,
            isEthereumBased = true,
            isTestNet = false,
            hasSubstrateRuntime = false,
            pushSupport = false,
            hasCrowdloans = false,
            supportProxy = false,
            multisigSupport = false,
            swap = "",
            customFee = "",
            governance = "",
            additional = null,
            connectionState = connectionState,
            nodeSelectionStrategy = ChainLocal.AutoBalanceStrategyLocal.UNIFORM,
            source = ChainLocal.Source.DEFAULT
        ),
        nodeSelectionPreferences = null,
        nodes = nodeUrls.mapIndexed { index, url ->
            ChainNodeLocal(
                chainId = CHAIN_ID,
                url = url,
                name = url,
                orderId = index,
                source = ChainNodeLocal.Source.DEFAULT
            )
        },
        assets = emptyList(),
        explorers = emptyList(),
        externalApis = emptyList()
    )
}
