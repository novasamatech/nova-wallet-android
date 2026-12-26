package io.novafoundation.nova.app.root.presentation.common

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.novafoundation.nova.common.interfaces.AppInitializer
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapExecutionTracking
import kotlinx.coroutines.launch

class SwapExecutionLifecycleObserver(
    private val swapExecutionTracking: SwapExecutionTracking,
    private val processLifecycle: Lifecycle,
) : DefaultLifecycleObserver, AppInitializer {

    override fun initialize() {
        processLifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                swapExecutionTracking.trackWhileForeground()
            }
        }
    }
}
