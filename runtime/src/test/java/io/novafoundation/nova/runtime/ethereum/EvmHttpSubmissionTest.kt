package io.novafoundation.nova.runtime.ethereum

import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.connection.ConnectionSecrets
import io.novafoundation.nova.runtime.multiNetwork.connection.autobalance.strategy.NodeSelectionStrategyProvider
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.web3j.protocol.core.Request
import org.web3j.protocol.core.methods.response.EthSendTransaction
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class EvmHttpSubmissionTest {

    @Test
    fun `a lost submission response never triggers a second HTTP write`() {
        val attempts = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            attempts.incrementAndGet()
            check(chain.request().body?.isOneShot() == true)
            throw IOException("lost response")
        }.build()
        val nodes = Chain.Nodes(
            autoBalanceStrategy = Chain.Nodes.AutoBalanceStrategy.ROUND_ROBIN,
            wssNodeSelectionStrategy = Chain.Nodes.NodeSelectionStrategy.AutoBalance,
            nodes = listOf("a", "b").mapIndexed { index, name ->
                Chain.Node(
                    chainId = "1",
                    unformattedUrl = "https://rpc-$name.invalid/",
                    name = name,
                    orderId = index,
                    isCustom = false
                )
            }
        )
        val secrets = ConnectionSecrets(emptyMap())
        val strategy = NodeSelectionStrategyProvider(secrets)
        val service = BalancingHttpWeb3jService(
            initialNodes = nodes,
            httpClient = client,
            strategyProvider = strategy
        )
        val request = Request("eth_sendRawTransaction", listOf("0x0102"), service, EthSendTransaction::class.java)

        val failure = runCatching { request.sendAsync().get(5, TimeUnit.SECONDS) }.exceptionOrNull()

        assertTrue(failure is ExecutionException && failure.cause is IOException)
        assertEquals(1, attempts.get())
    }
}
