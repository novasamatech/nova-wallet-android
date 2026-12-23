package io.novafoundation.nova.feature_account_impl.data.ethereum.transaction

import io.novafoundation.nova.core.ethereum.OpStackReceipt
import org.web3j.protocol.ObjectMapperFactory
import io.novafoundation.nova.core.ethereum.Web3Api
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.runtime.ext.ChainIds
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain.Node.ConnectionType
import io.novafoundation.nova.test_shared.whenever
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.Request
import org.web3j.protocol.core.Response
import org.web3j.protocol.core.methods.response.EthGetTransactionCount
import org.web3j.protocol.core.methods.response.EthGetTransactionReceipt
import org.web3j.protocol.core.methods.response.EthTransaction
import org.web3j.protocol.core.methods.response.TransactionReceipt
import org.web3j.protocol.websocket.events.NewHeadsNotification
import java.math.BigInteger
import java.util.concurrent.CompletableFuture
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class EvmTransactionWatcherTest {

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val chain = mock(Chain::class.java).apply { `when`(id).thenReturn("ethereum") }

    private val api = mock(Web3Api::class.java)

    private val firstNodeApi = mock(Web3Api::class.java)

    private val hash = "0x1234"

    private val sender = "0x5678"

    @Test
    fun `keeps polling after an RPC failure and prioritizes a late receipt`() = runTest {
        stubTransferConnection()
        var readCount = 0
        val lateReceipt = receipt(status = "0x1")
        stubReceipt {
            when (++readCount) {
                1 -> EthGetTransactionReceipt().apply { error = Response.Error(-32000, "unavailable") }
                3 -> EthGetTransactionReceipt().apply { result = lateReceipt }
                else -> EthGetTransactionReceipt()
            }
        }
        stubNonce(latestNonce = "0x5")

        assertEquals(
            EvmTransferOutcome.Included(successful = true, fee = null, blockHash = "0xa1", blockNumber = null),
            trackTransfer(4.toBigInteger(), Duration.ZERO)
        )
        assertEquals(3, readCount)
    }

    @Test
    fun `rechecks the receipt before declaring a replacement`() = runTest {
        stubTransferConnection()
        var readCount = 0
        val lateReceipt = receipt(status = "0x0")
        stubReceipt {
            if (++readCount == 11) EthGetTransactionReceipt().apply { result = lateReceipt } else EthGetTransactionReceipt()
        }
        stubNonce(latestNonce = "0x5")

        assertEquals(
            EvmTransferOutcome.Included(successful = false, fee = null, blockHash = "0xa1", blockNumber = null),
            trackTransfer(4.toBigInteger(), Duration.ZERO)
        )
        assertEquals(11, readCount)
    }

    @Test
    fun `marks a consumed nonce dropped only when the final receipt check is empty`() = runTest {
        stubTransferConnection()
        var readCount = 0
        stubReceipt {
            readCount++
            EthGetTransactionReceipt()
        }
        stubNonce(latestNonce = "0x5")

        val result = trackTransfer(4.toBigInteger(), Duration.ZERO)

        assertEquals(EvmTransferOutcome.Dropped, result)
        assertEquals(11, readCount)
    }

    @Test
    fun `long tracking writes a late receipt with actual fee and block`() = runTest {
        stubTransferConnection()
        val included = receipt(status = "0x1").apply {
            setGasUsed("0x5208")
            effectiveGasPrice = "0x3b9aca00"
            setBlockNumber("0x12")
        }
        var reads = 0
        stubReceipt {
            EthGetTransactionReceipt().apply {
                if (++reads == 32) result = included
            }
        }

        val outcome = trackTransfer(nonce = null, age = Duration.ZERO)

        assertEquals(
            EvmTransferOutcome.Included(successful = true, fee = 21_000_000_000_000.toBigInteger(), blockHash = "0xa1", blockNumber = 18.toBigInteger()),
            outcome
        )
        assertTrue(testScheduler.currentTime > 120_000L)
        verify(api, never()).ethGetTransactionCount(sender, DefaultBlockParameterName.LATEST)
    }

    @Test
    fun `young watch coalesces rapid heads then releases the subscription after the wait budget`() = runTest {
        stubTransferConnection()
        val heads = MutableSharedFlow<NewHeadsNotification>()
        `when`(chainRegistry.getEthereumApi(chain.id, ConnectionType.WSS)).thenReturn(api)
        `when`(api.newHeadsFlow()).thenReturn(heads)
        var reads = 0
        stubReceipt {
            reads++
            EthGetTransactionReceipt()
        }

        val watch = backgroundScope.async { trackTransfer(nonce = null, age = 116.seconds) }
        runCurrent()
        assertEquals(1, reads)
        assertEquals(1, heads.subscriptionCount.value)

        advanceTimeBy(1_000)
        heads.emit(NewHeadsNotification())
        runCurrent()
        assertEquals(1, reads)

        advanceTimeBy(1_000)
        repeat(4) { heads.emit(NewHeadsNotification()) }
        runCurrent()
        assertEquals(2, reads)

        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(0, heads.subscriptionCount.value)
        advanceTimeBy(8_000)
        runCurrent()
        assertEquals(3, reads)
        watch.cancel()
    }

    @Test
    fun `polling resolves a transfer when the heads subscription fails`() = runTest {
        stubTransferConnection()
        `when`(chainRegistry.getEthereumApi(chain.id, ConnectionType.WSS)).thenReturn(api)
        `when`(api.newHeadsFlow()).thenReturn(flow { error("Disconnected") })
        var reads = 0
        stubReceipt {
            EthGetTransactionReceipt().apply { if (++reads == 2) result = receipt("0x1") }
        }

        assertEquals(
            EvmTransferOutcome.Included(successful = true, fee = null, blockHash = "0xa1", blockNumber = null),
            trackTransfer(null, Duration.ZERO)
        )
        assertEquals(4_000L, testScheduler.currentTime)
    }

    @Test
    fun `expired pending transfers only check once for a receipt even when a nonce is known`() = runTest {
        stubTransferConnection()
        var reads = 0
        stubReceipt {
            reads++
            EthGetTransactionReceipt()
        }

        assertNull(trackTransfer(nonce = 4.toBigInteger(), age = 25.hours))

        assertEquals(1, reads)
        verify(api, never()).ethGetTransactionCount(sender, DefaultBlockParameterName.LATEST)
    }

    @Test
    fun `stale gift can prove replacement using confirmed nonce and empty receipt within a foreground window`() = runTest {
        stubTransferConnection()
        stubReceipt { EthGetTransactionReceipt() }
        stubNonce(latestNonce = "0x5")

        assertEquals(EvmTransferOutcome.Dropped, trackTransfer(4.toBigInteger(), 25.hours, recheckStaleNonce = true))
        assertEquals(36_000L, testScheduler.currentTime)
        verify(api, never()).newHeadsFlow()
    }

    @Test
    fun `stale gift remains pending when its nonce is still available at the deadline`() = runTest {
        stubTransferConnection()
        stubReceipt { EthGetTransactionReceipt() }
        stubNonce(latestNonce = "0x4")

        assertNull(trackTransfer(4.toBigInteger(), 25.hours, recheckStaleNonce = true))
        assertEquals(120_000L, testScheduler.currentTime)
    }

    @Test
    fun `young recovered transfers stop at their remaining time budget`() = runTest {
        stubTransferConnection()
        stubReceipt { EthGetTransactionReceipt() }

        assertNull(trackTransfer(nonce = null, age = 24.hours - 10.seconds))
        assertEquals(10_000L, testScheduler.currentTime)
    }

    @Test
    fun `an expired transfer is resolved if a reverted receipt exists`() = runTest {
        stubTransferConnection()
        val reverted = receipt(status = "0x0")
        stubReceipt { EthGetTransactionReceipt().apply { result = reverted } }

        val outcome = trackTransfer(nonce = 4.toBigInteger(), age = 25.hours)

        assertEquals(
            EvmTransferOutcome.Included(successful = false, fee = null, blockHash = "0xa1", blockNumber = null),
            outcome
        )
        verify(api, never()).ethGetTransactionCount(sender, DefaultBlockParameterName.LATEST)
    }

    @Test
    fun `a missing receipt status must not turn a reverted transfer into a success`() = runTest {
        stubTransferConnection()
        val incomplete = receipt("0x1").apply { status = null }
        var reads = 0
        stubReceipt {
            val next = if (++reads == 1) incomplete else receipt("0x0")
            EthGetTransactionReceipt().apply { result = next }
        }

        assertEquals(
            EvmTransferOutcome.Included(successful = false, fee = null, blockHash = "0xa1", blockNumber = null),
            trackTransfer(null, Duration.ZERO)
        )
        assertEquals(2, reads)
    }

    @Test
    fun `Base receipt includes publication cost for both success and revert`() = runTest {
        `when`(chain.id).thenReturn(ChainIds.BASE)
        stubTransferConnection()
        for (status in listOf("0x1", "0x0")) {
            val response = ObjectMapperFactory.getObjectMapper().readValue(
                """{"result":{"transactionHash":"$hash","blockHash":"0xa1","gasUsed":"0x5208","effectiveGasPrice":"0x2","l1Fee":"0x10","status":"$status"}}""",
                OpStackReceipt.RpcResponse::class.java
            )
            val request = mockRequest<OpStackReceipt.RpcResponse>()
            doReturn(request).`when`(api).opStackReceipt(hash)
            `when`(request.sendAsync()).thenReturn(CompletableFuture.completedFuture(response))

            val outcome = trackTransfer(null, Duration.ZERO) as EvmTransferOutcome.Included
            assertEquals(status == "0x1", outcome.successful)
            assertEquals(42_016.toBigInteger(), outcome.fee)
        }
    }

    @Test
    fun `an old transfer without a nonce is dropped once the first node knows neither its receipt nor the transaction`() = runTest {
        stubTransferConnection()
        stubReceipt { EthGetTransactionReceipt() }
        stubFirstNode()

        assertEquals(EvmTransferOutcome.Dropped, trackTransfer(nonce = null, age = 25.hours))
    }

    @Test
    fun `the first node confirms absence even when the regular read fails or has no API`() = runTest {
        stubFirstNode()
        assertEquals(EvmTransferOutcome.Dropped, trackTransfer(nonce = null, age = 25.hours))

        stubTransferConnection()
        stubReceipt { EthGetTransactionReceipt().apply { error = Response.Error(-32000, "unavailable") } }
        assertEquals(EvmTransferOutcome.Dropped, trackTransfer(nonce = null, age = 25.hours))
    }

    @Test
    fun `a failed read from the first node never confirms absence`() = runTest {
        stubTransferConnection()
        stubReceipt { EthGetTransactionReceipt() }
        val failure = """{"jsonrpc":"2.0","id":1,"error":{"code":-32000,"message":"Archive requests require a personal token"}}"""

        stubFirstNode(receipt = failure)
        assertNull(trackTransfer(nonce = null, age = 25.hours))

        stubFirstNode(transaction = failure)
        assertNull(trackTransfer(nonce = null, age = 25.hours))
    }

    @Test
    fun `a malformed receipt from the first node leaves the transfer pending`() = runTest {
        stubTransferConnection()
        stubReceipt { EthGetTransactionReceipt() }
        val malformedReceipts = listOf(
            """{"transactionHash":"$hash","blockHash":"0xa1"}""",
            """{"transactionHash":"$hash","status":"0x1"}""",
            """{"transactionHash":"0x9999","blockHash":"0xa1","status":"0x1"}"""
        )

        for (malformed in malformedReceipts) {
            stubFirstNode(receipt = rpcResult(malformed))
            assertNull(trackTransfer(nonce = null, age = 25.hours))
        }
    }

    @Test
    fun `a silent first node leaves the transfer pending and its request is cancelled`() = runTest {
        stubTransferConnection()
        stubReceipt { EthGetTransactionReceipt() }

        stubFirstNode()
        val receiptRequest = CompletableFuture<EthGetTransactionReceipt>()
        doReturn(requestOf(receiptRequest)).`when`(firstNodeApi).ethGetTransactionReceipt(hash)
        assertNull(trackTransfer(nonce = null, age = 25.hours))
        assertEquals(5_000L, testScheduler.currentTime)
        assertTrue(receiptRequest.isCancelled)

        stubFirstNode()
        val transactionRequest = CompletableFuture<EthTransaction>()
        doReturn(requestOf(transactionRequest)).`when`(firstNodeApi).ethGetTransactionByHash(hash)
        assertNull(trackTransfer(nonce = null, age = 25.hours))
        assertEquals(10_000L, testScheduler.currentTime)
        assertTrue(transactionRequest.isCancelled)
    }

    @Test
    fun `an old transfer stays pending when the first node cannot be used`() = runTest {
        stubTransferConnection()
        stubReceipt { EthGetTransactionReceipt() }
        whenever(chainRegistry.getFirstNodeEthereumApi(chain.id)).thenReturn(null)

        assertNull(trackTransfer(nonce = null, age = 25.hours))
    }

    @Test
    fun `a transaction still in the mempool stays pending`() = runTest {
        stubTransferConnection()
        stubReceipt { EthGetTransactionReceipt() }
        stubFirstNode(transaction = rpcResult("""{"hash":"$hash","blockHash":null}"""))

        assertNull(trackTransfer(nonce = null, age = 25.hours))
    }

    @Test
    fun `a receipt known only to the first node resolves both success and revert`() = runTest {
        stubTransferConnection()
        stubReceipt { EthGetTransactionReceipt() }

        for (status in listOf("0x1", "0x0")) {
            stubFirstNode(receipt = rpcResult("""{"transactionHash":"$hash","blockHash":"0xa1","status":"$status"}"""))

            assertEquals(
                EvmTransferOutcome.Included(successful = status == "0x1", fee = null, blockHash = "0xa1", blockNumber = null),
                trackTransfer(nonce = null, age = 25.hours)
            )
        }
    }

    @Test
    fun `a receipt from the regular read resolves an old transfer without asking the first node`() = runTest {
        stubTransferConnection()

        for (status in listOf("0x1", "0x0")) {
            val mined = receipt(status)
            stubReceipt { EthGetTransactionReceipt().apply { result = mined } }

            assertEquals(
                EvmTransferOutcome.Included(successful = status == "0x1", fee = null, blockHash = "0xa1", blockNumber = null),
                trackTransfer(nonce = null, age = 25.hours)
            )
        }
        verify(chainRegistry, never()).getFirstNodeEthereumApi(chain.id)
    }

    @Test
    fun `a malformed receipt from the regular read leaves the transfer pending without asking the first node`() = runTest {
        stubTransferConnection()
        stubFirstNode()
        val malformedReceipts = listOf(
            receipt("0x1").apply { status = null },
            receipt("0x1").apply { blockHash = null },
            receipt("0x1").apply { transactionHash = "0x9999" }
        )

        for (malformed in malformedReceipts) {
            stubReceipt { EthGetTransactionReceipt().apply { result = malformed } }
            assertNull(trackTransfer(nonce = null, age = 25.hours))
        }
        verify(chainRegistry, never()).getFirstNodeEthereumApi(chain.id)
    }

    @Test
    fun `the first node is asked from exactly 24 hours and not earlier`() = runTest {
        stubTransferConnection()
        stubReceipt { EthGetTransactionReceipt() }
        stubFirstNode()

        assertNull(trackTransfer(nonce = null, age = 24.hours - 1.milliseconds))
        verifyNoInteractions(firstNodeApi)

        assertEquals(EvmTransferOutcome.Dropped, trackTransfer(nonce = null, age = 24.hours))
    }

    @Test
    fun `transfers with a nonce never ask the first node`() = runTest {
        stubTransferConnection()
        stubReceipt { EthGetTransactionReceipt() }
        stubNonce(latestNonce = "0x4")
        stubFirstNode()

        assertNull(trackTransfer(nonce = 4.toBigInteger(), age = 25.hours))
        assertNull(trackTransfer(nonce = 4.toBigInteger(), age = 25.hours, recheckStaleNonce = true))

        verifyNoInteractions(firstNodeApi)
    }

    @Test
    fun `Base reads the first node through the OP Stack receipt`() = runTest {
        whenever(chain.id).thenReturn(ChainIds.BASE)
        stubTransferConnection()
        doReturn(completedRequest<OpStackReceipt.RpcResponse>(rpcResult("null"))).`when`(api).opStackReceipt(hash)

        stubFirstNode()
        doReturn(completedRequest<OpStackReceipt.RpcResponse>(rpcResult("null"))).`when`(firstNodeApi).opStackReceipt(hash)
        assertEquals(EvmTransferOutcome.Dropped, trackTransfer(nonce = null, age = 25.hours))

        val mined = """{"transactionHash":"$hash","blockHash":"0xa1","gasUsed":"0x5208","effectiveGasPrice":"0x2","l1Fee":"0x10","status":"0x0"}"""
        doReturn(completedRequest<OpStackReceipt.RpcResponse>(rpcResult(mined))).`when`(firstNodeApi).opStackReceipt(hash)
        assertEquals(
            EvmTransferOutcome.Included(successful = false, fee = 42_016.toBigInteger(), blockHash = "0xa1", blockNumber = null),
            trackTransfer(nonce = null, age = 25.hours)
        )
        verify(firstNodeApi, never()).ethGetTransactionReceipt(hash)
    }

    @Test
    fun `cancelling the check cancels the first node request without an outcome`() = runTest {
        stubTransferConnection()
        stubReceipt { EthGetTransactionReceipt() }
        stubFirstNode()
        val transactionRequest = CompletableFuture<EthTransaction>()
        doReturn(requestOf(transactionRequest)).`when`(firstNodeApi).ethGetTransactionByHash(hash)

        val check = backgroundScope.async { trackTransfer(nonce = null, age = 25.hours) }
        runCurrent()
        assertTrue(check.isActive)

        check.cancel()
        runCurrent()

        assertTrue(transactionRequest.isCancelled)
        assertTrue(check.isCancelled)
        assertEquals(0L, testScheduler.currentTime)
    }

    private suspend fun stubFirstNode(receipt: String = rpcResult("null"), transaction: String = rpcResult("null")) {
        whenever(chainRegistry.getFirstNodeEthereumApi(chain.id)).thenReturn(firstNodeApi)
        doReturn(completedRequest<EthGetTransactionReceipt>(receipt)).`when`(firstNodeApi).ethGetTransactionReceipt(hash)
        doReturn(completedRequest<EthTransaction>(transaction)).`when`(firstNodeApi).ethGetTransactionByHash(hash)
    }

    private fun rpcResult(result: String) = """{"jsonrpc":"2.0","id":1,"result":$result}"""

    private inline fun <reified T : Response<*>> completedRequest(body: String): Request<*, T> {
        val response = ObjectMapperFactory.getObjectMapper().readValue(body, T::class.java)
        return requestOf(CompletableFuture.completedFuture(response))
    }

    private fun <T : Response<*>> requestOf(response: CompletableFuture<T>): Request<*, T> {
        val request = mockRequest<T>()
        whenever(request.sendAsync()).thenReturn(response)
        return request
    }

    private suspend fun stubTransferConnection() {
        `when`(chainRegistry.getEthereumApi(chain.id, ConnectionType.HTTPS)).thenReturn(api)
    }

    private suspend fun TestScope.trackTransfer(nonce: BigInteger?, age: Duration, recheckStaleNonce: Boolean = false): EvmTransferOutcome? {
        val watcher = EvmTransactionWatcher(chainRegistry, testScheduler.timeSource)
        return watcher.trackTransfer(chain, hash, sender, nonce, age, recheckStaleNonce)
    }

    private fun receipt(status: String): TransactionReceipt = TransactionReceipt().apply {
        transactionHash = hash
        blockHash = "0xa1"
        this.status = status
    }

    private fun stubReceipt(result: () -> EthGetTransactionReceipt) {
        val request = mockRequest<EthGetTransactionReceipt>()
        `when`(request.sendAsync()).thenAnswer { CompletableFuture.completedFuture(result()) }
        doReturn(request).`when`(api).ethGetTransactionReceipt(hash)
    }

    private fun stubNonce(latestNonce: String) {
        val response = EthGetTransactionCount().apply { result = latestNonce }
        val request = mockRequest<EthGetTransactionCount>()
        `when`(request.sendAsync()).thenReturn(CompletableFuture.completedFuture(response))
        doReturn(request).`when`(api).ethGetTransactionCount(sender, DefaultBlockParameterName.LATEST)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Response<*>> mockRequest(): Request<*, T> = mock(Request::class.java) as Request<*, T>
}
