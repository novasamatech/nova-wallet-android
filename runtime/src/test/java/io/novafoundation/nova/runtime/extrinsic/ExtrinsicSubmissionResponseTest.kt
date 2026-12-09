package io.novafoundation.nova.runtime.extrinsic

import com.google.gson.Gson
import io.novafoundation.nova.runtime.call.MultiChainRuntimeCallsApi
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.connection.ChainConnection
import io.novafoundation.nova.runtime.network.rpc.RpcCalls
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.whenever
import io.novasama.substrate_sdk_android.runtime.extrinsic.signer.SendableExtrinsic
import io.novasama.substrate_sdk_android.wsrpc.SocketService
import io.novasama.substrate_sdk_android.wsrpc.exception.RpcException
import io.novasama.substrate_sdk_android.wsrpc.request.DeliveryType
import io.novasama.substrate_sdk_android.wsrpc.request.runtime.RuntimeRequest
import io.novasama.substrate_sdk_android.wsrpc.response.RpcError
import io.novasama.substrate_sdk_android.wsrpc.response.RpcResponse
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import java.io.IOException

class ExtrinsicSubmissionResponseTest {

    @Test
    fun `returns the node hash when no hash is expected`() {
        assertEquals("0xABCD", submit(nodeHash = "0xABCD").getOrThrow())
    }

    @Test
    fun `returns the node hash when the expected hash differs only in case`() {
        assertEquals("0xABCD", submit(nodeHash = "0xABCD", expectedHash = "0xabcd").getOrThrow())
    }

    @Test
    fun `fails when the node returns another hash`() {
        assertTrue(submit(nodeHash = "0x1234", expectedHash = "0xabcd").exceptionOrNull() is IOException)
    }

    @Test
    fun `propagates the SDK error when the node rejects the extrinsic`() {
        val error = RpcError(1010, "Invalid Transaction")
        assertTrue(submit(error = error, expectedHash = "0xabcd").exceptionOrNull() is RpcException)
    }

    private fun submit(nodeHash: String? = null, expectedHash: String? = null, error: RpcError? = null): Result<String> = runBlocking {
        val socket = mock(SocketService::class.java)
        val connection = mock(ChainConnection::class.java)
        val chainRegistry = mock(ChainRegistry::class.java)
        val runtimeCalls = mock(MultiChainRuntimeCallsApi::class.java)
        val extrinsic = mock(SendableExtrinsic::class.java)
        val cancellable = mock(SocketService.Cancellable::class.java)
        val rpc = RpcCalls(chainRegistry, runtimeCalls)
        val payload = "0x0102"
        val response = RpcResponse("2.0", nodeHash, 1, error)

        whenever(chainRegistry.getActiveConnection("chain")).thenReturn(connection)
        whenever(connection.socketService).thenReturn(socket)
        whenever(extrinsic.extrinsicHex).thenReturn(payload)
        whenever(socket.jsonMapper).thenReturn(Gson())
        whenever(socket.executeRequest(any<RuntimeRequest>(), any(), any())).thenAnswer { call ->
            val request = call.getArgument<RuntimeRequest>(0)
            assertEquals("author_submitExtrinsic", request.method)
            assertEquals(listOf(payload), request.params)
            assertEquals(DeliveryType.AT_MOST_ONCE, call.getArgument<DeliveryType>(1))
            call.getArgument<SocketService.ResponseListener<RpcResponse>>(2).onNext(response)
            cancellable
        }

        val result = runCatching { rpc.submitExtrinsic("chain", extrinsic, expectedHash) }
        verify(socket).executeRequest(any<RuntimeRequest>(), any(), any())
        result
    }
}
