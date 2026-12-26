package io.novafoundation.nova.feature_wallet_impl.domain.evm

import io.novafoundation.nova.common.di.scope.FeatureScope
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal data class EvmTransferKey(val chainId: String, val hash: String)

@FeatureScope
class FreshEvmSubmissions internal constructor(private val clock: TimeSource) {

    @Inject
    constructor() : this(TimeSource.Monotonic)

    private data class Submission(val started: TimeMark, val budget: Duration) {

        val remaining get() = budget - started.elapsedNow()
    }

    private val submissions = MutableStateFlow(emptyMap<EvmTransferKey, Submission>())

    internal fun register(key: EvmTransferKey, budget: Duration) {
        val fresh = Submission(clock.markNow(), budget)
        submissions.update { current -> current.filterValues { it.remaining.isPositive() } + (key to fresh) }
    }

    internal fun broadcastFinished(key: EvmTransferKey) {
        submissions.update { current ->
            val submission = current[key] ?: return@update current
            current + (key to submission.copy(started = clock.markNow()))
        }
    }

    internal fun remove(key: EvmTransferKey) {
        submissions.update { it - key }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun backgroundKeys(): Flow<Set<EvmTransferKey>> {
        val backgrounded = clock.markNow()
        return submissions.transformLatest { current ->
            while (true) {
                val remaining = current.mapValues { (_, submission) ->
                    val timeInBackground = minOf(backgrounded.elapsedNow(), submission.started.elapsedNow())
                    minOf(submission.remaining, 30.seconds - timeInBackground)
                }.filterValues { it.isPositive() }

                emit(remaining.keys)
                val nextExpiry = remaining.values.minOrNull() ?: break
                delay(nextExpiry)
            }
        }.distinctUntilChanged()
    }
}
