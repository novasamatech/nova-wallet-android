package io.novafoundation.nova.runtime.ethereum

import org.web3j.protocol.exceptions.ClientConnectionException

private const val UNAUTHORIZED = 401
private const val TOO_MANY_REQUESTS = 429

internal class EvmHttpException(private val code: Int) : ClientConnectionException("HTTP $code") {

    val isUnauthorized: Boolean
        get() = code == UNAUTHORIZED

    val isRateLimited: Boolean
        get() = code == TOO_MANY_REQUESTS

    /** The same read can succeed a moment later. */
    val isTemporary: Boolean
        get() = isRateLimited || code in 500..599
}
