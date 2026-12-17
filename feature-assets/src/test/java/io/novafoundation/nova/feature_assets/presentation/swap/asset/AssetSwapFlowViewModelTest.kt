package io.novafoundation.nova.feature_assets.presentation.swap.asset

import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_account_api.domain.account.SelectedMetaAccountChangeObserver
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_assets.R
import io.novafoundation.nova.feature_assets.domain.swap.SwapNetworkSelectionRepository
import io.novafoundation.nova.feature_assets.domain.swap.SwapTokenSelectionData
import io.novafoundation.nova.feature_assets.domain.swap.SwapTokenSelectionInteractor
import io.novafoundation.nova.feature_assets.presentation.AssetsRouter
import io.novafoundation.nova.feature_swap_api.presentation.navigation.SwapTokenSelectionCommunicator
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.eq
import org.mockito.Mockito.isNull
import io.novafoundation.nova.test_shared.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

@OptIn(ExperimentalCoroutinesApi::class)
class AssetSwapFlowViewModelTest {

    @Test
    fun `tap on a previously available token explains the current region restriction and keeps the picker open`() = runBlocking {
        val dispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(dispatcher)
        ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()
            override fun isMainThread() = true
        })
        try {
            val id = FullChainAssetId("chain", 0)
            val available = SwapTokenSelectionData(emptyList(), emptyList(), emptySet(), hasOpposite = false)
            val restricted = SwapTokenSelectionData(emptyList(), emptyList(), emptySet(), hasOpposite = false, regionRestricted = setOf(id))
            val catalogue = MutableStateFlow(available)
            val interactor = mock(SwapTokenSelectionInteractor::class.java)
            `when`(interactor.observe(eq(42L), isNull(), eq(false), any()))
                .thenReturn(catalogue)
            val formatter = mock(SwapTokenSelectionFormatter::class.java)
            val availableRow = mock(SwapTokenRow::class.java)
            `when`(availableRow.id).thenReturn(id)
            val restrictedRow = mock(SwapTokenRow::class.java)
            `when`(formatter.tokens(emptyMap(), available, null)).thenReturn(listOf(availableRow))
            `when`(formatter.tokens(emptyMap(), restricted, null)).thenReturn(listOf(restrictedRow))
            val networks = mock(SwapNetworkSelectionRepository::class.java)
            `when`(networks.savedNetworks()).thenReturn(flowOf(emptySet()))
            val router = mock(AssetsRouter::class.java)
            val resources = mock(ResourceManager::class.java)
            `when`(resources.getString(R.string.swap_select_receive_title)).thenReturn("Receive")
            `when`(resources.getString(R.string.common_all)).thenReturn("All")
            `when`(resources.getString(R.string.select_network_title)).thenReturn("Networks")
            `when`(resources.getString(R.string.swap_select_unavailable)).thenReturn("Unavailable")
            `when`(resources.getString(R.string.swap_region_unavailable)).thenReturn("Restricted region")
            val accounts = mock(AccountRepository::class.java)
            val observer = mock(SelectedMetaAccountChangeObserver::class.java)
            val communicator = mock(SwapTokenSelectionCommunicator::class.java)
            val request = SwapTokenSelectionCommunicator.Request("picker", false, null, null, 42)
            val viewModel = AssetSwapFlowViewModel(interactor, formatter, networks, router, resources, accounts, observer, communicator, request)
            try {
                withTimeout(5_000) {
                    viewModel.screen.first { availableRow in it.items }
                    catalogue.value = restricted
                    viewModel.screen.first { restrictedRow in it.items }
                }
                assertNull(viewModel.errorWithTitleLiveData.value)
                viewModel.select(availableRow.id)
                assertEquals("Unavailable" to "Restricted region", viewModel.errorWithTitleLiveData.value?.peekContent())
                verifyNoInteractions(communicator, router)
            } finally {
                viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
            }
        } finally {
            ArchTaskExecutor.getInstance().setDelegate(null)
            Dispatchers.resetMain()
        }
    }
}
