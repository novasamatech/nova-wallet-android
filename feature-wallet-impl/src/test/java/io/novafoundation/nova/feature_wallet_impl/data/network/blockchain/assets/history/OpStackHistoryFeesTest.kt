package io.novafoundation.nova.feature_wallet_impl.data.network.blockchain.assets.history

import io.novafoundation.nova.core.ethereum.OpStackReceipt
import io.novafoundation.nova.core.ethereum.Web3Api
import io.novafoundation.nova.runtime.ext.ChainIds
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.web3j.protocol.ObjectMapperFactory
import org.web3j.protocol.core.BatchRequest
import org.web3j.protocol.core.BatchResponse
import org.web3j.protocol.core.Request
import java.util.concurrent.CompletableFuture

class OpStackHistoryFeesTest {

    private val registry = mock(ChainRegistry::class.java)

    private val chain = mock(Chain::class.java)

    private val fees = OpStackHistoryFees(registry)

    @Test
    fun `imported Base history resolves and caches receipts independently of outgoing tracking`() = runTest {
        `when`(chain.id).thenReturn(ChainIds.BASE)
        val api = mock(Web3Api::class.java)
        val batch = mock(BatchRequest::class.java)
        val first = Request<String, OpStackReceipt.RpcResponse>()
        val second = Request<String, OpStackReceipt.RpcResponse>()
        first.id = 1L
        second.id = 2L
        `when`(registry.getEthereumApi(chain.id, Chain.Node.ConnectionType.HTTPS)).thenReturn(api)
        `when`(api.newBatch()).thenReturn(batch)
        `when`(api.opStackReceipt("0x11")).thenReturn(first)
        `when`(api.opStackReceipt("0x22")).thenReturn(second)
        val response = BatchResponse(listOf(first, second), listOf(receipt(2, "0x22", "0x20"), receipt(1, "0x11", "0x10")))
        `when`(batch.sendAsync()).thenReturn(CompletableFuture.completedFuture(response))

        val expected = mapOf("0x11" to 210_042_016.toBigInteger(), "0x22" to 42_034.toBigInteger())
        assertEquals(expected, fees.getFees(chain, mapOf("0x11" to 1_764_691_201L, "0x22" to 1_764_691_200L)))
        assertEquals(expected, fees.getFees(chain, mapOf("0x22" to 1_764_691_200L, "0x11" to 1_764_691_201L)))
        verify(api).newBatch()
    }

    @Test
    fun `incomplete Base Sepolia fee is unknown and can be retried`() = runTest {
        `when`(chain.id).thenReturn(ChainIds.BASE_SEPOLIA)
        val api = mock(Web3Api::class.java)
        val batch = mock(BatchRequest::class.java)
        val request = Request<String, OpStackReceipt.RpcResponse>()
        request.id = 1L
        `when`(registry.getEthereumApi(chain.id, Chain.Node.ConnectionType.HTTPS)).thenReturn(api)
        `when`(api.newBatch()).thenReturn(batch)
        `when`(api.opStackReceipt("0x11")).thenReturn(request)
        val malformed = receipt(1, "0x11", "0x10").apply { result.l1Fee = null }
        val valid = receipt(1, "0x11", "0x10")
        `when`(batch.sendAsync()).thenReturn(
            CompletableFuture.completedFuture(BatchResponse(listOf(request), listOf(malformed))),
            CompletableFuture.completedFuture(BatchResponse(listOf(request), listOf(valid)))
        )
        val timestamps = mapOf("0x11" to 1_763_568_001L)
        assertEquals(null, fees.getFees(chain, timestamps)["0x11"])
        assertEquals(210_042_016.toBigInteger(), fees.getFees(chain, timestamps)["0x11"])
    }

    @Test
    fun `Ethereum history needs no additional requests`() = runTest {
        `when`(chain.id).thenReturn(ChainIds.ETHEREUM)
        assertEquals(emptyMap<String, Any>(), fees.getFees(chain, mapOf("0x11" to 1_764_691_201L)))
        verifyNoInteractions(registry)
    }

    private fun receipt(id: Int, hash: String, published: String): OpStackReceipt.RpcResponse {
        return ObjectMapperFactory.getObjectMapper().readValue(
            """{"id":$id,"result":{"transactionHash":"$hash","blockHash":"0xa1",
            "gasUsed":"0x5208","effectiveGasPrice":"0x2","l1Fee":"$published","operatorFeeScalar":"0x64"}}""",
            OpStackReceipt.RpcResponse::class.java
        )
    }
}
