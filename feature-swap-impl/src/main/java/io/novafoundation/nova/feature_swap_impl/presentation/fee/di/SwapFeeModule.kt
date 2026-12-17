package io.novafoundation.nova.feature_swap_impl.presentation.fee.di

import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dagger.Module
import dagger.Provides
import dagger.multibindings.IntoMap
import io.novafoundation.nova.common.di.viewmodel.ViewModelKey
import io.novafoundation.nova.common.di.viewmodel.ViewModelModule
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapBreakdownLoader
import io.novafoundation.nova.feature_swap_impl.presentation.fee.SwapFeeDetailsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.fee.SwapFeeViewModel

@Module(includes = [ViewModelModule::class])
class SwapFeeModule {

    @Provides
    @IntoMap
    @ViewModelKey(SwapFeeViewModel::class)
    internal fun provideViewModel(
        breakdownLoader: SwapBreakdownLoader,
        formatter: SwapFeeDetailsFormatter,
    ): ViewModel {
        return SwapFeeViewModel(breakdownLoader = breakdownLoader, formatter = formatter)
    }

    @Provides
    fun provideViewModelCreator(
        fragment: Fragment,
        viewModelFactory: ViewModelProvider.Factory
    ): SwapFeeViewModel {
        return ViewModelProvider(fragment, viewModelFactory).get(SwapFeeViewModel::class.java)
    }
}
