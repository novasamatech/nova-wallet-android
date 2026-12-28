package io.novafoundation.nova.feature_swap_impl.presentation.history.filters.di

import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dagger.Module
import dagger.Provides
import dagger.multibindings.IntoMap
import io.novafoundation.nova.common.di.viewmodel.ViewModelKey
import io.novafoundation.nova.common.di.viewmodel.ViewModelModule
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.history.filters.SwapHistoryFiltersCommunicator
import io.novafoundation.nova.feature_swap_impl.presentation.history.filters.SwapHistoryFiltersViewModel

@Module(includes = [ViewModelModule::class])
class SwapHistoryFiltersModule {

    @Provides
    @IntoMap
    @ViewModelKey(SwapHistoryFiltersViewModel::class)
    fun provideViewModel(
        payload: SwapHistoryFiltersCommunicator.Request,
        communicator: SwapHistoryFiltersCommunicator,
        router: SwapRouter,
    ): ViewModel = SwapHistoryFiltersViewModel(payload = payload, communicator = communicator, router = router)

    @Provides
    fun provideViewModelCreator(fragment: Fragment, factory: ViewModelProvider.Factory): SwapHistoryFiltersViewModel {
        return ViewModelProvider(fragment, factory)[SwapHistoryFiltersViewModel::class.java]
    }
}
