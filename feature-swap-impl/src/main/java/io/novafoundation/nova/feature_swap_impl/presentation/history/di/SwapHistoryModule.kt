package io.novafoundation.nova.feature_swap_impl.presentation.history.di

import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dagger.Module
import dagger.Provides
import dagger.multibindings.IntoMap
import io.novafoundation.nova.common.di.viewmodel.ViewModelKey
import io.novafoundation.nova.common.di.viewmodel.ViewModelModule
import io.novafoundation.nova.common.mixin.retry.RetryMixin
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryInteractor
import io.novafoundation.nova.feature_swap_impl.data.SwapHistoryPriceSource
import io.novafoundation.nova.feature_swap_impl.presentation.history.filters.SwapHistoryFiltersCommunicator
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryViewModel
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry

@Module(includes = [ViewModelModule::class])
class SwapHistoryModule {

    @Provides
    @IntoMap
    @ViewModelKey(SwapHistoryViewModel::class)
    fun provideViewModel(
        selectedAccountUseCase: SelectedAccountUseCase,
        router: SwapRouter,
        historyInteractor: SwapHistoryInteractor,
        chainRegistry: ChainRegistry,
        historyFormatter: SwapHistoryFormatter,
        priceSource: SwapHistoryPriceSource,
        filtersCommunicator: SwapHistoryFiltersCommunicator,
        retryMixinFactory: RetryMixin.Factory,
    ): ViewModel {
        return SwapHistoryViewModel(
            selectedAccountUseCase = selectedAccountUseCase,
            router = router,
            retryMixinFactory = retryMixinFactory,
            historyInteractor = historyInteractor,
            chainRegistry = chainRegistry,
            historyFormatter = historyFormatter,
            priceSource = priceSource,
            filtersCommunicator = filtersCommunicator,
        )
    }

    @Provides
    fun provideViewModelCreator(fragment: Fragment, viewModelFactory: ViewModelProvider.Factory): SwapHistoryViewModel {
        return ViewModelProvider(fragment, viewModelFactory).get(SwapHistoryViewModel::class.java)
    }
}
