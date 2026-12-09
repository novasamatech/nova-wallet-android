package io.novafoundation.nova.app.root.navigation.navigators.swap

import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.lifecycle.SavedStateHandle
import androidx.navigation.NavAction
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import io.novafoundation.nova.app.R
import io.novafoundation.nova.app.root.navigation.holders.RootNavigationHolder
import io.novafoundation.nova.app.root.navigation.holders.SplitScreenNavigationHolder
import io.novafoundation.nova.app.root.navigation.navigators.NavigationHoldersRegistry
import io.novafoundation.nova.app.root.navigation.navigators.Navigator
import io.novafoundation.nova.common.resources.ContextManager
import io.novafoundation.nova.test_shared.whenever
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

class SwapCompletionNavigationTest {

    private val context = mock(ContextManager::class.java)

    private val splitHolder = SplitScreenNavigationHolder(context)

    private val rootHolder = RootNavigationHolder(context)

    private val registry = NavigationHoldersRegistry(splitHolder, rootHolder)

    private val commonNavigator = mock(Navigator::class.java)

    private val controller = mock(NavController::class.java)

    private val destination = mock(NavDestination::class.java)

    private val mainEntry = mock(NavBackStackEntry::class.java)

    private val mainSavedState = SavedStateHandle()

    private val swapTabNavigator = SwapTabNavigator(registry)

    private val navigator = SwapNavigator(registry, commonNavigator, swapTabNavigator)

    @Before
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        ArchTaskExecutor.getInstance().setDelegate(ImmediateTaskExecutor())

        splitHolder.attach(controller)
        whenever(controller.currentDestination).thenReturn(destination)
        whenever(destination.getAction(R.id.action_finish_swap_flow)).thenReturn(NavAction(0))
        whenever(controller.popBackStack()).thenReturn(true)
        whenever(controller.getBackStackEntry(R.id.mainFragment)).thenReturn(mainEntry)
        whenever(mainEntry.savedStateHandle).thenReturn(mainSavedState)
    }

    @After
    fun tearDown() {
        ArchTaskExecutor.getInstance().setDelegate(null)
        Dispatchers.resetMain()
    }

    @Test
    fun `tab completion is delivered to the main screen once and then cleared`() = runTest(UnconfinedTestDispatcher()) {
        navigator.finishSwap(returnToTab = true)
        whenever(controller.currentBackStackEntry).thenReturn(mainEntry)

        var completions = 0
        navigator.observeSwapCompletions()
            .onEach { completions++ }
            .launchIn(backgroundScope)

        assertEquals(1, completions)
        assertTrue(hasNoPendingMark())
    }

    @Test
    fun `standalone completion leaves no completion mark`() {
        navigator.finishSwap(returnToTab = false)

        assertTrue(hasNoPendingMark())
    }

    @Test
    fun `tab completion without the main screen in the back stack still closes the flow`() {
        whenever(controller.getBackStackEntry(R.id.mainFragment)).thenThrow(IllegalArgumentException())

        navigator.finishSwap(returnToTab = true)

        verify(controller).popBackStack()
        assertTrue(hasNoPendingMark())
    }

    @Test
    fun `tab completion closes result and retains the main screen`() {
        navigator.finishSwap(returnToTab = true)
        verify(controller).popBackStack()
        verify(controller, never()).navigate(R.id.action_finish_swap_flow, null, null, null)
        verifyNoInteractions(commonNavigator)
    }

    @Test
    fun `standalone completion pops the swap flow to its caller`() {
        navigator.finishSwap(returnToTab = false)
        verify(controller).navigate(R.id.action_finish_swap_flow, null, null, null)
        verify(controller, never()).popBackStack()
        verifyNoInteractions(commonNavigator)
    }

    private fun hasNoPendingMark(): Boolean = mainSavedState.keys().all { mainSavedState.get<Any?>(it) == null }

    private class ImmediateTaskExecutor : TaskExecutor() {

        override fun executeOnDiskIO(runnable: Runnable) = runnable.run()

        override fun postToMainThread(runnable: Runnable) = runnable.run()

        override fun isMainThread() = true
    }
}
