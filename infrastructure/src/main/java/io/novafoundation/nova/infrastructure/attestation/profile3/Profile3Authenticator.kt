package io.novafoundation.nova.infrastructure.attestation.profile3

import com.google.gson.Gson
import com.google.gson.JsonPrimitive
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.StringReader
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull

class Profile3Authenticator(
    private val provider: Profile3AccessTokenProvider,
    gson: Gson
) {

    private val errorAdapter = gson.getAdapter(ErrorEnvelope::class.java)

    /** Cached HTTP responses can be used before network admission. */
    @Throws(IOException::class)
    internal suspend fun token(endpoint: HttpUrl): Profile3TokenRecord {
        val record = provider.token(endpoint)
        requireTokenOrigin(endpoint, record)
        return record
    }

    @Throws(IOException::class)
    suspend fun authorizeNetwork(endpoint: HttpUrl): Profile3TokenRecord {
        val record = token(endpoint)
        provider.beforeNetwork(endpoint)
        return record
    }

    /** Returns true only for a complete denial of the exact bearer used for this request. */
    @Throws(IOException::class)
    suspend fun recordResponse(
        record: Profile3TokenRecord,
        status: Int,
        headers: Map<String, List<String>>,
        body: ByteArray?,
        isHead: Boolean = false
    ): Boolean {
        fun header(name: String) = headers.entries.filter { it.key.equals(name, ignoreCase = true) }.flatMap { it.value }
        val json = header("Content-Type").singleOrNull()?.toMediaTypeOrNull()?.subtype == "json"
        val envelope = if (json && body != null && body.size <= ERROR_PEEK_BYTES) errorEnvelope(body.toString(Charsets.UTF_8)) else null
        val code = envelope?.error?.code?.takeIf { it.isString }?.asString
        val sharedRateLimit = status == 429 && envelope?.isRpcError() != true
        if (sharedRateLimit || status == 503) {
            provider.recordResponse(record, status, code, header("Retry-After").singleOrNull())
        }
        if (status != 401 || !header("WWW-Authenticate").isBearerDenial() || (!isHead && code != "invalid_token")) return false
        provider.invalidate(record)
        return true
    }

    private fun errorEnvelope(body: String): ErrorEnvelope? = runCatching {
        JsonReader(StringReader(body)).use { reader ->
            reader.isLenient = false
            val envelope = errorAdapter.read(reader)
            if (reader.peek() == JsonToken.END_DOCUMENT) envelope else null
        }
    }.getOrNull()

    @Throws(IOException::class)
    internal fun requireTokenOrigin(endpoint: HttpUrl, record: Profile3TokenRecord) {
        if (canonicalProfile3Origin(endpoint) != record.scope.origin) throw IOException("Profile-3 bearer origin mismatch")
    }

    @androidx.annotation.Keep
    private class ErrorEnvelope(val jsonrpc: JsonPrimitive?, val error: ErrorDetail?) {

        fun isRpcError(): Boolean {
            val code = error?.code ?: return false
            return jsonrpc?.isString == true && jsonrpc.asString == "2.0" && code.isNumber && code.asString.toLongOrNull() != null
        }
    }

    @androidx.annotation.Keep
    private class ErrorDetail(val code: JsonPrimitive?)

    internal companion object {
        const val ERROR_PEEK_BYTES = 4_096L
    }
}

internal fun List<String>.isBearerDenial() = size == 1 && single().equals("Bearer error=\"invalid_token\"", ignoreCase = true)
