package io.novafoundation.nova.feature_account_impl.data.ethereum.transaction

import org.mockito.Mockito.never
import io.novafoundation.nova.core.ethereum.Web3Api
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.web3j.crypto.Hash
import org.web3j.protocol.core.Request
import org.web3j.protocol.core.Response
import org.web3j.protocol.core.methods.response.EthSendTransaction
import java.util.concurrent.CompletableFuture

@OptIn(ExperimentalCoroutinesApi::class)
class EvmTransactionBroadcastTest {

    private val api = mock(Web3Api::class.java)

    private val signedBytes = "0x010203"

    @Test
    fun `uses the local hash when an acknowledged transaction was already known to the node`() = runTest {
        stubSubmission(CompletableFuture.completedFuture(EthSendTransaction().apply { error = Response.Error(-32000, "already known") }))

        val outcome = runCatching { api.broadcast(signedBytes, Hash.sha3(signedBytes)) }
        assertTrue(outcome.exceptionOrNull() is EvmSubmissionException.Pending)
        verify(api).ethSendRawTransaction(signedBytes)
    }

    @Test
    fun `switches to monitoring the local hash when sending times out`() = runTest {
        val sendResponse = CompletableFuture<EthSendTransaction>()
        stubSubmission(sendResponse)

        val outcome = runCatching { api.broadcast(signedBytes, Hash.sha3(signedBytes)) }
        assertTrue(outcome.exceptionOrNull() is EvmSubmissionException.Pending)
        assertEquals(15_000L, testScheduler.currentTime)
        assertTrue(sendResponse.isCancelled)
        verify(api).ethSendRawTransaction(signedBytes)
    }

    @Test
    fun `reports invalid sender as a definitive rejection`() = runTest {
        stubSubmission(CompletableFuture.completedFuture(EthSendTransaction().apply { error = Response.Error(-32000, "invalid sender") }))

        val result = runCatching { api.broadcast(signedBytes, Hash.sha3(signedBytes)) }

        assertEquals(Hash.sha3(signedBytes), (result.exceptionOrNull() as EvmSubmissionException.Rejected).hash)
        verify(api).ethSendRawTransaction(signedBytes)
    }

    @Test
    fun `insufficient funds is a failed send and never an acknowledgement`() = runTest {
        val error = Response.Error(-32000, "insufficient funds for gas * price + value")
        stubSubmission(CompletableFuture.completedFuture(EthSendTransaction().apply { this.error = error }))

        val outcome = runCatching { api.broadcast(signedBytes, Hash.sha3(signedBytes)) }

        assertTrue(outcome.exceptionOrNull() is EvmSubmissionException.Rejected)
    }

    @Test
    fun `only the hash of the signed payload acknowledges its submission`() = runTest {
        val hash = Hash.sha3(signedBytes)
        stubSubmission(CompletableFuture.completedFuture(EthSendTransaction().apply { result = "0xwrong" }))
        val mismatch = runCatching { api.broadcast(signedBytes, hash) }
        assertTrue(mismatch.exceptionOrNull() is EvmSubmissionException.Pending)

        stubSubmission(CompletableFuture.completedFuture(EthSendTransaction().apply { result = hash }))
        api.broadcast(signedBytes, hash)
    }

    @Test
    fun `rejects a mismatched local hash before contacting the node`() = runTest {
        val outcome = runCatching { api.broadcast(signedBytes, Hash.sha3("0x0011")) }

        assertTrue(outcome.exceptionOrNull() is IllegalArgumentException)
        verify(api, never()).ethSendRawTransaction(signedBytes)
    }

    @Suppress("UNCHECKED_CAST")
    private fun stubSubmission(response: CompletableFuture<EthSendTransaction>) {
        val request = mock(Request::class.java) as Request<*, EthSendTransaction>
        `when`(request.sendAsync()).thenReturn(response)
        doReturn(request).`when`(api).ethSendRawTransaction(signedBytes)
    }
}
