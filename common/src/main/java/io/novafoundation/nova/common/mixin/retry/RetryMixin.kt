package io.novafoundation.nova.common.mixin.retry

import io.novafoundation.nova.common.mixin.api.Retriable
import kotlinx.coroutines.flow.Flow

/**
 * Owns one independently retryable read. Create a separate instance for unrelated reads.
 * Every active observation of this instance restarts when the user retries.
 */
interface RetryMixin : Retriable {

    interface Factory {

        /** [readContext] is a diagnostic label for the read, without user or operation identifiers. */
        fun create(readContext: String, onCancel: (() -> Unit)? = null): RetryMixin
    }

    /**
     * Applies [transform] once per attempt so the caller owns loading and error presentation.
     * The source is recreated on the first subscription, retry and later resubscription.
     */
    fun <T, R> observe(source: () -> Flow<T>, transform: (Flow<T>) -> Flow<R>): Flow<R>

    fun reportError(error: Throwable)
}
