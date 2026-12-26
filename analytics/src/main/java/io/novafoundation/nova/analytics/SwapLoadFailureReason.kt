package io.novafoundation.nova.analytics

import java.io.IOException
import java.util.concurrent.TimeoutException

enum class SwapLoadFailureReason(val value: String) {
    NETWORK_ERROR("network_error"),
    UNKNOWN("unknown");

    companion object {

        fun from(error: Throwable): SwapLoadFailureReason {
            val networkFailure = generateSequence(error) { it.cause }.any { it is IOException || it is TimeoutException }
            return if (networkFailure) NETWORK_ERROR else UNKNOWN
        }
    }
}
