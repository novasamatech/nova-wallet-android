package io.novafoundation.nova.feature_swap_impl.presentation.history.details.di

import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dagger.Module
import dagger.Provides
import dagger.multibindings.IntoMap
import io.novafoundation.nova.common.di.viewmodel.ViewModelKey
import io.novafoundation.nova.common.di.viewmodel.ViewModelModule
import io.novafoundation.nova.common.mixin.retry.RetryMixin
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.CopyValueMixin
import io.novafoundation.nova.common.view.bottomSheet.description.DescriptionBottomSheetLauncher
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapContinuationLoader
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsPayload
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsProvider
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsViewModel

@Module(includes = [ViewModelModule::class])
class SwapHistoryDetailsModule {

    @Provides
    @IntoMap
    @ViewModelKey(SwapHistoryDetailsViewModel::class)
    internal fun provideViewModel(
        router: SwapRouter,
        externalActions: ExternalActions.Presentation,
        copyValueMixin: CopyValueMixin,
        payload: SwapHistoryDetailsPayload,
        selectedAccountUseCase: SelectedAccountUseCase,
        detailsProvider: SwapHistoryDetailsProvider,
        retryMixinFactory: RetryMixin.Factory,
        continuationLoader: SwapContinuationLoader,
        resourceManager: ResourceManager,
        descriptionBottomSheetLauncher: DescriptionBottomSheetLauncher,
    ): ViewModel {
        return SwapHistoryDetailsViewModel(
            router = router,
            externalActions = externalActions,
            copyValueMixin = copyValueMixin,
            payload = payload,
            selectedAccountUseCase = selectedAccountUseCase,
            detailsProvider = detailsProvider,
            retryMixinFactory = retryMixinFactory,
            continuationLoader = continuationLoader,
            resourceManager = resourceManager,
            descriptionBottomSheetLauncher = descriptionBottomSheetLauncher,
        )
    }

    @Provides
    fun provideViewModelCreator(fragment: Fragment, viewModelFactory: ViewModelProvider.Factory): SwapHistoryDetailsViewModel {
        return ViewModelProvider(fragment, viewModelFactory).get(SwapHistoryDetailsViewModel::class.java)
    }
}
