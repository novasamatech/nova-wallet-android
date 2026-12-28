package io.novafoundation.nova.feature_swap_impl.domain.swap

import android.util.Log
import io.novafoundation.nova.common.di.scope.FeatureScope
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapExecutionTracking
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderRepository
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val DEFAULT_POLL_INTERVAL = 10.seconds

@FeatureScope
class ExternalSwapExecutionTracker @Inject constructor(
    private val orderRepository: ExchangerAOrderRepository,
    private val depositReconciler: ExternalSwapDepositReconciler,
    private val orderAnalytics: ExternalSwapOrderAnalytics,
) : SwapExecutionTracking {

    // A list and a detail screen may both observe the same order during a navigation transition.
    private val visibleOrders = MutableStateFlow<Map<Any, Set<OrderAttemptKey>>>(emptyMap())

    private val unavailableOrdersState = MutableStateFlow<Set<OrderAttemptKey>>(emptySet())

    internal val unavailableOrders: StateFlow<Set<OrderAttemptKey>> = unavailableOrdersState.asStateFlow()

    internal fun <T> trackWhileVisible(source: Flow<T>, orderKeys: (T) -> Set<OrderAttemptKey>): Flow<T> = flow {
        val observer = Any()
        try {
            source.collect { value ->
                val keys = orderKeys(value)
                visibleOrders.update { it + (observer to keys) }
                emit(value)
            }
        } finally {
            visibleOrders.update { it - observer }
        }
    }

    internal suspend fun refreshMissingResult(key: OrderAttemptKey) {
        refreshSafely("final result") { orderRepository.refreshMissingResult(key) }
    }

    override suspend fun trackWhileForeground() {
        try {
            coroutineScope {
                val trackedOrders = mutableSetOf<OrderAttemptKey>()
                fun track(key: OrderAttemptKey) {
                    if (trackedOrders.add(key)) launch { trackOrder(key) }
                }

                runCatchingCancellable {
                    orderRepository.unfinishedOrderKeys().forEach(::track)
                }.onFailure { failure ->
                    Log.w("Swaps", "Could not load unfinished external orders", failure)
                }

                visibleOrders.collect { observers -> observers.values.forEach { it.forEach(::track) } }
            }
        } finally {
            unavailableOrdersState.value = emptySet()
        }
    }

    private suspend fun trackOrder(key: OrderAttemptKey) {
        try {
            while (true) {
                val interval = runCatchingCancellable {
                    val execution = orderRepository.getExecutionForTracking(key) ?: return
                    if (!execution.awaitsProviderResult) return

                    refreshStatus(key)
                    if (!execution.isSimulated) refreshSafely("deposit transaction") { depositReconciler.reconcile(key) }

                    val updated = orderRepository.getExecutionForTracking(key) ?: return
                    if (!updated.awaitsProviderResult) return

                    updated.pollAfterSeconds?.takeIf { it > 0 }?.seconds ?: DEFAULT_POLL_INTERVAL
                }.getOrElse { failure ->
                    Log.w("Swaps", "Could not load external order for tracking", failure)
                    DEFAULT_POLL_INTERVAL
                }

                delay(interval)
                visibleOrders.first { observers -> observers.values.any { key in it } }
            }
        } finally {
            unavailableOrdersState.update { it - key }
        }
    }

    private suspend fun refreshStatus(key: OrderAttemptKey) {
        runCatchingCancellable {
            currentCoroutineContext().ensureActive()
            val settled = orderRepository.refreshExecution(key)
            // The final status is already saved, so the next session will not see this transition again.
            if (settled != null) withContext(NonCancellable) { orderAnalytics.orderSettled(key.metaAccountId, settled) }
            currentCoroutineContext().ensureActive()
        }.onSuccess {
            unavailableOrdersState.update { it - key }
        }.onFailure { failure ->
            unavailableOrdersState.update { it + key }
            Log.w("Swaps", "Could not refresh external order provider status (${failure.javaClass.simpleName})")
        }
    }

    private suspend inline fun refreshSafely(source: String, refresh: () -> Unit) {
        runCatchingCancellable {
            currentCoroutineContext().ensureActive()
            refresh()
        }.onFailure { failure ->
            Log.w("Swaps", "Could not refresh external order $source (${failure.javaClass.simpleName})")
        }
    }
}
