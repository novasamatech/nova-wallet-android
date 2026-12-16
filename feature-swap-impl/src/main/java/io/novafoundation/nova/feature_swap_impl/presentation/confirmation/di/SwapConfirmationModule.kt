package io.novafoundation.nova.feature_swap_impl.presentation.confirmation.di

import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.SwapFeeFormatter
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dagger.Module
import dagger.Provides
import dagger.multibindings.IntoMap
import io.novafoundation.nova.common.data.network.AppLinksProvider
import io.novafoundation.nova.common.address.AddressIconGenerator
import io.novafoundation.nova.common.di.viewmodel.ViewModelKey
import io.novafoundation.nova.common.di.viewmodel.ViewModelModule
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.validation.ValidationExecutor
import io.novafoundation.nova.common.view.bottomSheet.description.DescriptionBottomSheetLauncher
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.presenatation.account.wallet.WalletUiUseCase
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_account_api.presenatation.navigation.ExtrinsicNavigationWrapper
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapInteractor
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapExecutionInteractor
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.data.SwapTermsPreferences
import io.novafoundation.nova.feature_swap_impl.presentation.common.SlippageAlertMixinFactory
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapConfirmationDetailsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationLoader
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationPayloadMapper
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_impl.presentation.confirmation.SwapConfirmationViewModel
import io.novafoundation.nova.feature_swap_impl.presentation.main.input.SwapMaxActionProviderFactory
import io.novafoundation.nova.feature_wallet_api.domain.ArbitraryAssetUseCase
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TokenRepository
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.v2.FeeLoaderMixinV2
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.feature_swap_impl.presentation.common.analytics.SwapExecutionAnalytics

@Module(includes = [ViewModelModule::class])
class SwapConfirmationModule {

    @Provides
    @IntoMap
    @ViewModelKey(SwapConfirmationViewModel::class)
    fun provideViewModel(
        swapRouter: SwapRouter,
        swapInteractor: SwapInteractor,
        accountRepository: AccountRepository,
        chainRegistry: ChainRegistry,
        walletUiUseCase: WalletUiUseCase,
        slippageAlertMixinFactory: SlippageAlertMixinFactory,
        addressIconGenerator: AddressIconGenerator,
        validationExecutor: ValidationExecutor,
        tokenRepository: TokenRepository,
        externalActions: ExternalActions.Presentation,
        appLinksProvider: AppLinksProvider,
        feeLoaderMixinFactory: FeeLoaderMixinV2.Factory,
        swapFeeFormatter: SwapFeeFormatter,
        descriptionBottomSheetLauncher: DescriptionBottomSheetLauncher,
        assetUseCase: ArbitraryAssetUseCase,
        maxActionProviderFactory: SwapMaxActionProviderFactory,
        operationLoader: SwapOperationLoader,
        operationPayload: SwapOperationPayload,
        operationMapper: SwapOperationPayloadMapper,
        confirmationDetailsFormatter: SwapConfirmationDetailsFormatter,
        resourceManager: ResourceManager,
        extrinsicNavigationWrapper: ExtrinsicNavigationWrapper,
        executionAnalytics: SwapExecutionAnalytics,
        termsPreferences: SwapTermsPreferences,
        executionInteractor: SwapExecutionInteractor,
    ): ViewModel {
        return SwapConfirmationViewModel(
            swapRouter = swapRouter,
            swapInteractor = swapInteractor,
            accountRepository = accountRepository,
            chainRegistry = chainRegistry,
            walletUiUseCase = walletUiUseCase,
            slippageAlertMixinFactory = slippageAlertMixinFactory,
            addressIconGenerator = addressIconGenerator,
            validationExecutor = validationExecutor,
            tokenRepository = tokenRepository,
            externalActions = externalActions,
            appLinksProvider = appLinksProvider,
            operationLoader = operationLoader,
            operationPayload = operationPayload,
            operationMapper = operationMapper,
            feeLoaderMixinFactory = feeLoaderMixinFactory,
            swapFeeFormatter = swapFeeFormatter,
            descriptionBottomSheetLauncher = descriptionBottomSheetLauncher,
            arbitraryAssetUseCase = assetUseCase,
            maxActionProviderFactory = maxActionProviderFactory,
            swapConfirmationDetailsFormatter = confirmationDetailsFormatter,
            resourceManager = resourceManager,
            extrinsicNavigationWrapper = extrinsicNavigationWrapper,
            executionAnalytics = executionAnalytics,
            termsPreferences = termsPreferences,
            executionInteractor = executionInteractor,
        )
    }

    @Provides
    fun provideViewModelCreator(
        fragment: Fragment,
        viewModelFactory: ViewModelProvider.Factory
    ): SwapConfirmationViewModel {
        return ViewModelProvider(fragment, viewModelFactory).get(SwapConfirmationViewModel::class.java)
    }
}
