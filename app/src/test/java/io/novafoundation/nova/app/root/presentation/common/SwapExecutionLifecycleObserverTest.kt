package io.novafoundation.nova.app.root.presentation.common

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapExecutionTracking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

@OptIn(ExperimentalCoroutinesApi::class)
class SwapExecutionLifecycleObserverTest {

    @Test
    fun `tracking starts once per foreground even when the root is initialized again`() = runTest {
        val owner = mock(LifecycleOwner::class.java)
        val lifecycle = LifecycleRegistry.createUnsafe(owner)
        `when`(owner.lifecycle).thenReturn(lifecycle)
        val events = mutableListOf<String>()
        val tracking = object : SwapExecutionTracking {
            override suspend fun trackWhileForeground() {
                events += "started"
                try {
                    awaitCancellation()
                } finally {
                    events += "stopped"
                }
            }
        }
        val observer = SwapExecutionLifecycleObserver(tracking, lifecycle)

        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            lifecycle.currentState = Lifecycle.State.STARTED
            observer.initialize()
            runCurrent()
            observer.initialize()
            runCurrent()
            assertEquals(listOf("started"), events)

            lifecycle.currentState = Lifecycle.State.CREATED
            runCurrent()
            assertEquals(listOf("started", "stopped"), events)

            lifecycle.currentState = Lifecycle.State.STARTED
            runCurrent()
            assertEquals(listOf("started", "stopped", "started"), events)
        } finally {
            lifecycle.currentState = Lifecycle.State.DESTROYED
            runCurrent()
            Dispatchers.resetMain()
        }
    }
}
