package io.novafoundation.nova.common.base

import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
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
class ObserveAndResumeTest {

    @Test
    fun `pause releases upstream and resume observes again until view is destroyed`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val owner = mock(LifecycleOwner::class.java)
        val lifecycle = LifecycleRegistry.createUnsafe(owner)
        `when`(owner.lifecycle).thenReturn(lifecycle)
        val fragment = mock(Fragment::class.java)
        `when`(fragment.viewLifecycleOwner).thenReturn(owner)
        val screen = TestScreen(fragment)
        var subscriptions = 0
        var active = 0
        val values = mutableListOf<Int>()
        val source = flow {
            subscriptions++
            active++
            try {
                emit(subscriptions)
                awaitCancellation()
            } finally {
                active--
            }
        }

        try {
            lifecycle.currentState = Lifecycle.State.CREATED
            with(screen) { source.observeAndResume(values::add) }
            runCurrent()
            assertEquals(0, subscriptions)

            lifecycle.currentState = Lifecycle.State.RESUMED
            runCurrent()
            assertEquals(1, active)
            assertEquals(listOf(1), values)

            lifecycle.currentState = Lifecycle.State.STARTED
            runCurrent()
            assertEquals(0, active)

            lifecycle.currentState = Lifecycle.State.RESUMED
            runCurrent()
            assertEquals(1, active)
            assertEquals(listOf(1, 2), values)

            lifecycle.currentState = Lifecycle.State.DESTROYED
            runCurrent()
            assertEquals(0, active)
            assertEquals(2, subscriptions)
        } finally {
            lifecycle.currentState = Lifecycle.State.DESTROYED
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    private class TestScreen(override val fragment: Fragment) : BaseFragmentMixin<BaseViewModel> {

        override val viewModel: BaseViewModel = mock(BaseViewModel::class.java)

        override fun initViews() = Unit

        override fun inject() = Unit

        override fun subscribe(viewModel: BaseViewModel) = Unit
    }
}
