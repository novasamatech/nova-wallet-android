package io.novafoundation.nova.feature_swap_impl.presentation.history.filters.di

import androidx.fragment.app.Fragment
import dagger.BindsInstance
import dagger.Subcomponent
import io.novafoundation.nova.common.di.scope.ScreenScope
import io.novafoundation.nova.feature_swap_impl.presentation.history.filters.SwapHistoryFiltersCommunicator
import io.novafoundation.nova.feature_swap_impl.presentation.history.filters.SwapHistoryFiltersFragment

@ScreenScope
@Subcomponent(modules = [SwapHistoryFiltersModule::class])
interface SwapHistoryFiltersComponent {

    @Subcomponent.Factory
    interface Factory {

        fun create(
            @BindsInstance fragment: Fragment,
            @BindsInstance payload: SwapHistoryFiltersCommunicator.Request,
        ): SwapHistoryFiltersComponent
    }

    fun inject(fragment: SwapHistoryFiltersFragment)
}
