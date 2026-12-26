package io.novafoundation.nova.feature_swap_impl.presentation.history.filters

import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFilters
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFilters.Route
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFilters.Status
import io.novafoundation.nova.test_shared.argThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

class SwapHistoryFiltersViewModelTest {

    private val communicator = mock(SwapHistoryFiltersCommunicator::class.java)

    private val router = mock(SwapRouter::class.java)

    @Test
    fun `draft changes and reset are not published before apply`() = runTest {
        val viewModel = viewModel()
        viewModel.statusChanged(Status.COMPLETED, checked = false)
        viewModel.routeChanged(Route.CHANGE_NOW, checked = false)
        assertFalse(viewModel.state.first().completed.checked)
        assertTrue(viewModel.state.first().resetEnabled)
        verifyNoInteractions(communicator, router)

        viewModel.resetClicked()
        val reset = viewModel.state.first()
        assertTrue(reset.completed.checked)
        assertTrue(reset.changeNow.checked)
        assertFalse(reset.resetEnabled)
        viewModel.applyClicked()
        viewModel.applyClicked()
        verify(communicator).respond(argThat { it.filters == SwapHistoryFilters() })
        verify(router, times(1)).back()
    }

    @Test
    fun `back discards the draft and does not apply even after a repeated tap`() {
        val viewModel = viewModel()
        viewModel.statusChanged(Status.COMPLETED, checked = false)
        viewModel.backClicked()
        viewModel.applyClicked()
        viewModel.backClicked()

        verifyNoInteractions(communicator)
        verify(router, times(1)).back()
    }

    @Test
    fun `the final selected switch is disabled and unselected choices remain enabled`() = runTest {
        val viewModel = viewModel(SwapHistoryFilters(statuses = setOf(Status.PENDING), routes = setOf(Route.ON_CHAIN)))
        val state = viewModel.state.first()

        assertTrue(state.pending.checked)
        assertFalse(state.pending.enabled)
        assertTrue(state.completed.enabled)
        assertFalse(state.onChain.enabled)
        assertTrue(state.changeNow.enabled)
        viewModel.statusChanged(Status.PENDING, checked = false)
        viewModel.routeChanged(Route.ON_CHAIN, checked = false)
        viewModel.applyClicked()
        verify(communicator).respond(argThat { it.filters.statuses == setOf(Status.PENDING) && it.filters.routes == setOf(Route.ON_CHAIN) })
    }

    private fun viewModel(filters: SwapHistoryFilters = SwapHistoryFilters()) = SwapHistoryFiltersViewModel(
        payload = SwapHistoryFiltersCommunicator.Request(filters = filters),
        communicator = communicator,
        router = router,
    )
}
