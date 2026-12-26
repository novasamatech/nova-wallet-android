package io.novafoundation.nova.runtime.ethereum

import android.util.Log
import com.neovisionaries.ws.client.OpeningHandshakeException
import com.neovisionaries.ws.client.WebSocket
import com.neovisionaries.ws.client.WebSocketAdapter
import com.neovisionaries.ws.client.WebSocketException
import com.neovisionaries.ws.client.WebSocketFactory
import com.neovisionaries.ws.client.WebSocketFrame
import com.neovisionaries.ws.client.WebSocketState
import io.novafoundation.nova.common.data.network.rpc.SocketServiceFactory
import io.novafoundation.nova.common.utils.LOG_TAG
import io.novafoundation.nova.infrastructure.attestation.profile3.Profile3Authenticator
import io.novafoundation.nova.infrastructure.attestation.profile3.Profile3TokenRecord
import kotlinx.coroutines.flow.first
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.connection.NodeWithSaturatedUrl
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import io.novasama.substrate_sdk_android.wsrpc.SocketService
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

private const val HANDSHAKE_TIMEOUT_MILLIS = 10_000L

/** One instance per chain connection. The SDK calls createSocket synchronously while holding its state lock. */
class EvmRpcWebSocketFactory @Inject constructor(
    private val socketServiceFactory: SocketServiceFactory,
    private val evmRpcProxy: EvmRpcProxy,
    private val profile3Authenticator: Profile3Authenticator
) : WebSocketFactory() {

    private sealed interface CloseReason {
        class HandshakeRejected(val failure: OpeningHandshakeException) : CloseReason

        class ConnectionFailed(val failure: WebSocketException) : CloseReason

        data object Disconnected : CloseReason

        class RpcUnavailable(val code: Int) : CloseReason
    }

    private class Opening(
        val node: Chain.Node,
        val fallback: String?,
        val record: Profile3TokenRecord,
        val socket: WebSocket
    ) : WebSocketAdapter() {

        val prepared = AtomicReference<WebSocket?>(socket)

        val handshake = CompletableDeferred<Unit>()

        val closed = CompletableDeferred<CloseReason>()

        override fun onConnected(websocket: WebSocket, headers: Map<String, List<String>>) {
            websocket.removeHeaders("Authorization")
            handshake.complete(Unit)
        }

        override fun onConnectError(websocket: WebSocket, exception: WebSocketException) {
            val reason = if (exception is OpeningHandshakeException) CloseReason.HandshakeRejected(exception) else CloseReason.ConnectionFailed(exception)
            closed.complete(reason)
            handshake.complete(Unit)
        }

        override fun onDisconnected(websocket: WebSocket, server: WebSocketFrame?, client: WebSocketFrame?, byServer: Boolean) {
            closed.complete(CloseReason.Disconnected)
        }
    }

    private val webSocketFactory = socketServiceFactory.webSocketFactory

    @Volatile
    private var opening: Opening? = null

    @Throws(IOException::class)
    override fun createSocket(uri: String): WebSocket {
        val active = opening
        if (active == null || active.node.unformattedUrl != uri) return webSocketFactory.createSocket(uri)

        // The SDK may reconnect before the close callback has switched nodes. Never reuse a handshake.
        return active.prepared.getAndSet(null)
            ?: active.fallback?.let { webSocketFactory.createSocket(it) }
            ?: throw IOException("RPC socket requires a fresh authorization")
    }

    fun upstreamFailed(code: Int) {
        opening?.closed?.complete(CloseReason.RpcUnavailable(code))
    }

    internal suspend fun configuredNode(): Chain.Node = evmRpcProxy.nodeFlow().first { it.isSuccess }.getOrThrow()

    internal fun createSocketService() = socketServiceFactory.create(this)

    internal suspend fun useProxy(
        socketService: SocketService,
        fallback: String?,
        connect: suspend (NodeWithSaturatedUrl) -> Unit
    ) {
        val session = try {
            withTimeoutOrNull(RPC_AUTH_TIMEOUT_MILLIS) { prepare(fallback) }
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            Log.w(LOG_TAG, "RPC proxy preparation failed: ${failure.javaClass.simpleName}")
            return
        } ?: run {
            Log.w(LOG_TAG, "RPC proxy authorization timed out")
            return
        }

        currentCoroutineContext().ensureActive()
        opening = session
        try {
            connect(NodeWithSaturatedUrl(node = session.node, saturatedUrl = session.node.unformattedUrl))
            withTimeoutOrNull(HANDSHAKE_TIMEOUT_MILLIS) { session.handshake.await() } ?: run {
                Log.w(LOG_TAG, "RPC proxy handshake timed out")
                return
            }
            val reason = session.closed.await()
            // Stop SDK reconnects before invalidating the token, which may involve storage I/O.
            if (fallback == null) socketService.pause()
            when (reason) {
                is CloseReason.HandshakeRejected -> recordFailure(session.record, reason.failure)
                is CloseReason.ConnectionFailed -> Log.w(LOG_TAG, "Could not connect to the RPC proxy: ${reason.failure.error}")
                is CloseReason.RpcUnavailable -> Log.w(LOG_TAG, "RPC proxy upstream unavailable: ${reason.code}")
                CloseReason.Disconnected -> Unit
            }
        } finally {
            opening = null
            // nv-websocket's disconnect() is a no-op during the opening handshake.
            if (session.socket.state == WebSocketState.CONNECTING) {
                runCatching { session.socket.socket?.close() }
                    .onFailure { Log.w(LOG_TAG, "Closing the RPC socket failed: ${it.javaClass.simpleName}") }
            }
        }
    }

    @Throws(IOException::class)
    private suspend fun prepare(fallback: String?): Opening {
        val endpoint = evmRpcProxy.endpoint()
        val record = profile3Authenticator.authorizeNetwork(endpoint)
        val node = endpoint.toNovaNode()
        val socket = webSocketFactory.createSocket(node.unformattedUrl)
        val session = Opening(node = node, fallback = fallback, record = record, socket = socket)
        socket.addHeader("Authorization", "Bearer ${record.accessToken}")
        socket.addListener(session)
        return session
    }

    private suspend fun recordFailure(record: Profile3TokenRecord, failure: OpeningHandshakeException) {
        try {
            profile3Authenticator.recordResponse(record, failure.statusLine.statusCode, failure.headers, failure.body)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            Log.w(LOG_TAG, "Could not record the proxy handshake rejection: ${error.javaClass.simpleName}")
        }
    }
}
