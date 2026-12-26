package io.novafoundation.nova.feature_swap_impl.domain

import io.novafoundation.nova.common.data.memory.ComputationalCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

internal class TestComputationalCache : ComputationalCache {
    private val values = mutableMapOf<String, Any?>()

    @Suppress("UNCHECKED_CAST")
    override suspend fun <T> useCache(key: String, scope: CoroutineScope, computation: suspend CoroutineScope.() -> T): T {
        if (!values.containsKey(key)) values[key] = computation(scope)
        return values[key] as T
    }

    override fun <T> useSharedFlow(key: String, scope: CoroutineScope, flowLazy: suspend CoroutineScope.() -> Flow<T>): Flow<T> = error("Not used")
}
