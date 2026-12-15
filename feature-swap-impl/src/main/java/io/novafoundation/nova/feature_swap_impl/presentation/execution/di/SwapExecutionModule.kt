package io.novafoundation.nova.feature_swap_impl.presentation.execution.di

import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapExecutionInteractor
import io.novafoundation.nova.feature_swap_impl.presentation.execution.SwapExecutionProgressFormatter
import io.novafoundation.nova.common.validation.ValidationExecutor
import io.novafoundation.nova.common.utils.CopyValueMixin
import dagger.Module
import dagger.Provides
import dagger.multibindings.IntoMap
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.common.di.viewmodel.ViewModelKey
import io.novafoundation.nova.common.di.viewmodel.ViewModelModule
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.view.bottomSheet.description.DescriptionBottomSheetLauncher
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapInteractor
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapConfirmationDetailsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationLoader
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapContinuationLoader
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_impl.presentation.execution.SwapExecutionViewModel
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.v2.FeeLoaderMixinV2
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.feature_wallet_api.data.repository.UsdRateRepository

@Module(includes = [ViewModelModule::class])
class SwapExecutionModule {

    @Provides
    @IntoMap
    @ViewModelKey(SwapExecutionViewModel::class)
    internal fun provideViewModel(
        operationLoader: SwapOperationLoader,
        continuationLoader: SwapContinuationLoader,
        operationPayload: SwapOperationPayload,
        executionInteractor: SwapExecutionInteractor,
        progressFormatter: SwapExecutionProgressFormatter,
        validationExecutor: ValidationExecutor,
        copyValueMixin: CopyValueMixin,
        savedState: SwapExecutionSavedState,
        externalActions: ExternalActions.Presentation,
        swapInteractor: SwapInteractor,
        resourceManager: ResourceManager,
        router: SwapRouter,
        chainRegistry: ChainRegistry,
        tokenFormatter: TokenFormatter,
        confirmationDetailsFormatter: SwapConfirmationDetailsFormatter,
        feeLoaderMixinFactory: FeeLoaderMixinV2.Factory,
        descriptionBottomSheetLauncher: DescriptionBottomSheetLauncher,
        analyticsService: AnalyticsService,
        usdRateRepository: UsdRateRepository,
    ): ViewModel {
        return SwapExecutionViewModel(
            operationLoader = operationLoader,
            continuationLoader = continuationLoader,
            operationPayload = operationPayload,
            executionInteractor = executionInteractor,
            progressFormatter = progressFormatter,
            validationExecutor = validationExecutor,
            copyValueMixin = copyValueMixin,
            savedState = savedState,
            externalActions = externalActions,
            swapInteractor = swapInteractor,
            resourceManager = resourceManager,
            router = router,
            chainRegistry = chainRegistry,
            tokenFormatter = tokenFormatter,
            confirmationDetailsFormatter = confirmationDetailsFormatter,
            feeLoaderMixinFactory = feeLoaderMixinFactory,
            descriptionBottomSheetLauncher = descriptionBottomSheetLauncher,
            analyticsService = analyticsService,
            usdRateRepository = usdRateRepository
        )
    }

    @Provides
    fun provideViewModelCreator(
        fragment: Fragment,
        viewModelFactory: ViewModelProvider.Factory
    ): SwapExecutionViewModel {
        return ViewModelProvider(fragment, viewModelFactory).get(SwapExecutionViewModel::class.java)
    }
}
