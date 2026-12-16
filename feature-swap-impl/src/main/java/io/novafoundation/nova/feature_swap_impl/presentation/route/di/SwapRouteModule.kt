package io.novafoundation.nova.feature_swap_impl.presentation.route.di

import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dagger.Module
import dagger.Provides
import dagger.multibindings.IntoMap
import io.novafoundation.nova.common.data.network.AppLinksProvider
import io.novafoundation.nova.common.di.viewmodel.ViewModelKey
import io.novafoundation.nova.common.di.viewmodel.ViewModelModule
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_impl.presentation.route.SwapRouteDetailsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationLoader
import io.novafoundation.nova.feature_swap_impl.presentation.route.SwapRouteViewModel

@Module(includes = [ViewModelModule::class])
class SwapRouteModule {

    @Provides
    @IntoMap
    @ViewModelKey(SwapRouteViewModel::class)
    fun provideViewModel(
        operationLoader: SwapOperationLoader,
        formatter: SwapRouteDetailsFormatter,
        router: SwapRouter,
        appLinksProvider: AppLinksProvider,
        operationPayload: SwapOperationPayload,
    ): ViewModel {
        return SwapRouteViewModel(
            operationLoader = operationLoader,
            formatter = formatter,
            router = router,
            appLinksProvider = appLinksProvider,
            operationPayload = operationPayload,
        )
    }

    @Provides
    fun provideViewModelCreator(
        fragment: Fragment,
        viewModelFactory: ViewModelProvider.Factory
    ): SwapRouteViewModel {
        return ViewModelProvider(fragment, viewModelFactory).get(SwapRouteViewModel::class.java)
    }
}
