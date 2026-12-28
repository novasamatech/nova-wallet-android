package io.novafoundation.nova.runtime.ethereum

import io.novafoundation.nova.infrastructure.InfrastructureUrls
import io.novafoundation.nova.infrastructure.attestation.profile3.Profile3Authenticator
import io.novafoundation.nova.infrastructure.attestation.profile3.Profile3HttpCall
import io.novafoundation.nova.infrastructure.attestation.profile3.Profile3PreparationException
import io.novafoundation.nova.infrastructure.resolve
import io.novafoundation.nova.runtime.ext.ChainIds
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.io.IOException
import io.novafoundation.nova.common.utils.runCatchingCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import org.web3j.protocol.exceptions.ClientConnectionException

internal const val RPC_AUTH_TIMEOUT_MILLIS = 5_000L
internal const val RPC_RECONNECT_DELAY_MILLIS = 5_000L

// eRPC can report these upstream failures inside a successful HTTP response, especially for batches.
private const val CAPACITY_EXCEEDED = -32005
private const val MISSING_DATA = -32014
private const val NODE_TIMEOUT = -32015
private const val UNAUTHORIZED = -32016

internal fun isProxyUnavailable(code: Int): Boolean = when (code) {
    CAPACITY_EXCEEDED, MISSING_DATA, NODE_TIMEOUT, UNAUTHORIZED -> true
    else -> false
}

// TODO(NW-2488): Add Base's /8453 route when eRPC has upstreams for that network.
internal fun Chain.supportsRpcProxy(): Boolean = source == Chain.Source.DEFAULT && id == ChainIds.ETHEREUM

internal fun HttpUrl.toNovaNode() = Chain.Node(
    chainId = ChainIds.ETHEREUM,
    unformattedUrl = toString().replaceFirst("https://", "wss://"),
    name = "Nova",
    orderId = 0,
    isCustom = false
)

class EvmRpcProxy(
    private val infrastructureUrls: InfrastructureUrls,
    private val profile3Authenticator: Profile3Authenticator
) : Interceptor {

    @Volatile
    private var lastFailure: TimeMark? = null

    val available: Boolean
        get() = lastFailure?.elapsedNow()?.let { it >= RETRY_INTERVAL } ?: true

    internal fun createClient(submissionClient: OkHttpClient): OkHttpClient {
        return submissionClient.newBuilder()
            .apply { interceptors().add(0, this@EvmRpcProxy) }
            .cache(null)
            .followSslRedirects(false)
            .build()
    }

    @Throws(IOException::class)
    suspend fun endpoint(): HttpUrl = infrastructureUrls.resolve("/v1/erpc/evm/1")

    internal fun nodeFlow(): Flow<Result<Chain.Node>> = flow {
        while (true) {
            val result = runCatchingCancellable {
                withTimeoutOrNull(RPC_AUTH_TIMEOUT_MILLIS) { endpoint().toNovaNode() }
                    ?: throw IOException("RPC configuration timed out")
            }
            emit(result)
            if (result.isSuccess) break
            delay(RPC_RECONNECT_DELAY_MILLIS)
        }
    }

    @Throws(ClientConnectionException::class)
    internal fun checkReadError(code: Int) {
        if (isProxyUnavailable(code)) {
            lastFailure = TimeSource.Monotonic.markNow()
            throw ClientConnectionException("RPC proxy unavailable ($code)")
        }
    }

    @Throws(IOException::class)
    override fun intercept(chain: Interceptor.Chain): Response {
        val call = Profile3HttpCall(chain = chain, authenticator = profile3Authenticator, bootstrapTimeoutMillis = RPC_AUTH_TIMEOUT_MILLIS)
        val response = try {
            call.executeNetwork {
                val url = endpoint()
                val request = chain.request()
                val builder = request.newBuilder().url(url)
                if (request.body?.isOneShot() != true) builder.tag(EvmRpcProxy::class.java, this)
                builder.build()
            }
        } catch (failure: IOException) {
            if (chain.call().isCanceled()) throw failure
            lastFailure = TimeSource.Monotonic.markNow()

            // A one-shot submission can only switch routes before any RPC has left the device.
            if (failure is Profile3PreparationException && chain.request().body?.isOneShot() == true) {
                return chain.proceed(chain.request())
            }
            throw failure
        }

        if (!response.isSuccessful) lastFailure = TimeSource.Monotonic.markNow()
        return response
    }

    private companion object {
        val RETRY_INTERVAL = 30.seconds
    }
}
