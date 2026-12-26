package io.novafoundation.nova.feature_swap_impl.presentation.history.details.di

import androidx.fragment.app.Fragment
import dagger.BindsInstance
import dagger.Subcomponent
import io.novafoundation.nova.common.di.scope.ScreenScope
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsFragment
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsPayload

@Subcomponent(modules = [SwapHistoryDetailsModule::class])
@ScreenScope
interface SwapHistoryDetailsComponent {

    @Subcomponent.Factory
    interface Factory {

        fun create(
            @BindsInstance fragment: Fragment,
            @BindsInstance payload: SwapHistoryDetailsPayload,
        ): SwapHistoryDetailsComponent
    }

    fun inject(fragment: SwapHistoryDetailsFragment)
}
