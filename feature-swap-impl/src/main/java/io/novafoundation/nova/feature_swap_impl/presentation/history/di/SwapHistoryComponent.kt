package io.novafoundation.nova.feature_swap_impl.presentation.history.di

import androidx.fragment.app.Fragment
import dagger.BindsInstance
import dagger.Subcomponent
import io.novafoundation.nova.common.di.scope.ScreenScope
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFragment

@Subcomponent(modules = [SwapHistoryModule::class])
@ScreenScope
interface SwapHistoryComponent {

    @Subcomponent.Factory
    interface Factory {

        fun create(
            @BindsInstance fragment: Fragment,
        ): SwapHistoryComponent
    }

    fun inject(fragment: SwapHistoryFragment)
}
