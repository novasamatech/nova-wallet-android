package io.novafoundation.nova.infrastructure.attestation.profile3

import io.novafoundation.nova.infrastructure.attestation.HEADER_CHALLENGE
import io.novafoundation.nova.infrastructure.attestation.HEADER_CLIENT_ID
import io.novafoundation.nova.infrastructure.attestation.HEADER_PROFILE
import io.novafoundation.nova.infrastructure.attestation.HEADER_SIGNATURE
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer

/** One HTTP exchange, with at most one replay after a verified bearer rejection. */
class Profile3HttpCall(
    private val chain: Interceptor.Chain,
    private val authenticator: Profile3Authenticator,
    private val bootstrapTimeoutMillis: Long
) {

    @Throws(IOException::class)
    internal fun executeWithCache(): Response {
        val request = chain.request()
        val record = blocking { authenticator.token(request.url) }
        return execute(request, record, authenticator::token)
    }

    /** Only failures before the first proceed are eligible for transport fallback. */
    @Throws(IOException::class, Profile3PreparationException::class)
    fun executeNetwork(prepare: suspend () -> Request): Response {
        val request: Request
        val record: Profile3TokenRecord
        try {
            request = blocking(prepare)
            record = blocking { authenticator.authorizeNetwork(request.url) }
        } catch (failure: IOException) {
            val cause = failure.cause
            val cancelled = cause is CancellationException && cause !is TimeoutCancellationException || cause is InterruptedException
            if (chain.call().isCanceled() || Thread.currentThread().isInterrupted || cancelled) throw failure
            throw Profile3PreparationException(failure)
        }
        return execute(request, record, authenticator::authorizeNetwork)
    }

    @Throws(IOException::class)
    private fun execute(original: Request, record: Profile3TokenRecord, renew: suspend (HttpUrl) -> Profile3TokenRecord): Response {
        val body = original.body
        val replayable = body?.let { !it.isOneShot() && !it.isDuplex() } ?: true
        val request = if (body != null && replayable) {
            val bytes = Buffer().apply(body::writeTo).readByteArray()
            original.newBuilder().method(original.method, bytes.toRequestBody(body.contentType())).build()
        } else {
            original
        }
        var response = chain.proceed(request.withBearer(record))
        try {
            if (!recordResponse(record, response) || !replayable) return response
            response.close()
            val renewed = blocking { renew(request.url) }
            response = chain.proceed(request.withBearer(renewed))
            recordResponse(renewed, response)
            return response
        } catch (failure: Exception) {
            response.close()
            throw failure
        }
    }

    @Throws(IOException::class)
    private fun Request.withBearer(record: Profile3TokenRecord): Request {
        authenticator.requireTokenOrigin(url, record)
        return newBuilder()
            .removeHeader(HEADER_PROFILE)
            .removeHeader(HEADER_CLIENT_ID)
            .removeHeader(HEADER_CHALLENGE)
            .removeHeader(HEADER_SIGNATURE)
            .removeHeader("X-App-Attest-Assertion")
            .header("Authorization", "Bearer ${record.accessToken}")
            .build()
    }

    @Throws(IOException::class)
    private fun recordResponse(record: Profile3TokenRecord, response: Response): Boolean {
        if (response.code != 401 && response.code != 429 && response.code != 503) return false
        if (canonicalProfile3Origin(response.request.url) != record.scope.origin) return false
        val isHead = response.request.method == "HEAD"
        // Read one extra byte so a truncated error envelope cannot look like a complete denial.
        val body = if (isHead) {
            null
        } else {
            runCatching { response.peekBody(Profile3Authenticator.ERROR_PEEK_BYTES + 1).bytes() }.getOrNull()
        }
        return blocking {
            authenticator.recordResponse(record, response.code, response.headers.toMultimap(), body, isHead = isHead)
        }
    }

    @Throws(IOException::class)
    private fun <T> blocking(work: suspend () -> T): T = try {
        runBlocking {
            withTimeout(bootstrapTimeoutMillis) {
                if (chain.call().isCanceled()) throw CancellationException("HTTP call cancelled")
                val result = async { work() }
                val cancellation = launch {
                    while (isActive) {
                        if (chain.call().isCanceled()) {
                            result.cancel()
                            break
                        }
                        delay(50)
                    }
                }
                try {
                    result.await()
                } finally {
                    cancellation.cancel()
                }
            }
        }
    } catch (cancelled: CancellationException) {
        throw InterruptedIOException("Profile-3 request cancelled or timed out").apply { initCause(cancelled) }
    } catch (failure: IOException) {
        throw failure
    } catch (failure: Exception) {
        throw IOException("Profile-3 authentication failed", failure)
    }
}
