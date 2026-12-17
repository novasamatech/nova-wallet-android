package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.common.di.scope.FeatureScope
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** A persisted SIGNING without its live owner is safe to review again only before hash persistence. */
@FeatureScope
class SwapOrderSessions @Inject constructor() {

    private val owners = MutableStateFlow<Map<OrderAttemptKey, String>>(emptyMap())

    fun observeOwner(key: OrderAttemptKey): Flow<String?> = owners.map { it[key] }.distinctUntilChanged()

    fun acquire(key: OrderAttemptKey, owner: String): Boolean {
        val previous = owners.getAndUpdate { if (key in it) it else it + (key to owner) }
        return key !in previous
    }

    fun release(key: OrderAttemptKey, owner: String) {
        owners.update { if (it[key] == owner) it - key else it }
    }
}
