package io.novafoundation.nova.common.mixin.retry

import android.util.Log
import androidx.lifecycle.MutableLiveData
import io.novafoundation.nova.common.R
import io.novafoundation.nova.common.mixin.api.RetryPayload
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.Event
import io.novafoundation.nova.common.utils.flowOfAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onSubscription

class RealRetryMixinFactory(
    private val resourceManager: ResourceManager
) : RetryMixin.Factory {

    override fun create(readContext: String, onCancel: (() -> Unit)?): RetryMixin {
        return RealRetryMixin(resourceManager, readContext, onCancel)
    }
}

private class RealRetryMixin(
    private val resourceManager: ResourceManager,
    private val readContext: String,
    private val onCancel: (() -> Unit)?,
) : RetryMixin {

    private val retries = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    override val retryEvent = MutableLiveData<Event<RetryPayload>>()

    override fun <T, R> observe(source: () -> Flow<T>, transform: (Flow<T>) -> Flow<R>): Flow<R> {
        return retries.onSubscription { emit(Unit) }
            .flatMapLatest {
                var reportedError: Throwable? = null
                val attempt = flowOfAll { source() }
                    .catch { error ->
                        if (error is CancellationException) throw error
                        reportedError = error
                        reportError(error)
                        throw error
                    }
                flowOfAll { transform(attempt) }
                    .catch { error ->
                        if (error is CancellationException) throw error
                        if (error !== reportedError) reportError(error)
                    }
            }
    }

    override fun reportError(error: Throwable) {
        if (error is CancellationException) throw error
        Log.w("RetryMixin", "Could not load $readContext", error)
        retryEvent.postValue(
            Event(
                RetryPayload(
                    title = resourceManager.getString(R.string.common_error_general_title),
                    message = resourceManager.getString(R.string.common_undefined_error_message),
                    onRetry = { retries.tryEmit(Unit) },
                    onCancel = onCancel,
                )
            )
        )
    }
}
