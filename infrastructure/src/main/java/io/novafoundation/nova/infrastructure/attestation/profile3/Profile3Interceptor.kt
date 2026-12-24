package io.novafoundation.nova.infrastructure.attestation.profile3

import io.novafoundation.nova.infrastructure.attestation.peekErrorCode
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Response
import retrofit2.HttpException

class Profile3Interceptor(
    private val authenticator: Profile3Authenticator,
    private val bootstrapTimeoutMillis: Long = 150_000L
) : Interceptor {

    @Throws(IOException::class)
    override fun intercept(chain: Interceptor.Chain): Response {
        val call = Profile3HttpCall(chain = chain, authenticator = authenticator, bootstrapTimeoutMillis = bootstrapTimeoutMillis)
        return call.executeWithCache()
    }
}

/** Runs after the native HTTP cache, so a rate cooldown does not discard a fresh cached response. */
class Profile3NetworkAdmission(private val provider: Profile3AccessTokenProvider) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        try {
            runBlocking { provider.beforeNetwork(chain.request().url) }
        } catch (failure: IOException) {
            throw failure
        } catch (failure: Exception) {
            throw IOException("Profile-3 network admission failed", failure)
        }
        return chain.proceed(chain.request())
    }
}

/**
 * Whether the backend denied the bearer token of this failed call. For a replayable request [Profile3Interceptor] returns
 * that answer only after sending it again with a fresh token, so the backend keeps denying this client's tokens.
 */
internal fun HttpException.isProfile3BearerDenial(): Boolean {
    val response = response() ?: return false
    if (code() != 401 || !response.headers().values("WWW-Authenticate").isBearerDenial()) return false
    return response.raw().request.method == "HEAD" || response.errorBody()?.contentType()?.subtype == "json" && peekErrorCode() == "invalid_token"
}
