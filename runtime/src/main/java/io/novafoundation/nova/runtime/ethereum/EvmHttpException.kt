package io.novafoundation.nova.runtime.ethereum

import org.web3j.protocol.exceptions.ClientConnectionException

private const val TOO_MANY_REQUESTS = 429

internal class EvmHttpException(private val code: Int) : ClientConnectionException("HTTP $code") {

    /** The same read can succeed a moment later. */
    val isTemporary: Boolean
        get() = code == TOO_MANY_REQUESTS || code in 500..599
}
