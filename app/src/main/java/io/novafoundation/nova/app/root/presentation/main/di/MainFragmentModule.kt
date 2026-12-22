package io.novafoundation.nova.app.root.presentation.main.di

import io.novafoundation.nova.feature_swap_api.domain.swap.SwapContinuationIndicator
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dagger.Module
import dagger.Provides
import dagger.multibindings.IntoMap
import io.novafoundation.nova.app.root.presentation.RootRouter
import io.novafoundation.nova.app.root.presentation.main.MainViewModel
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.common.data.legal.LegalConsentRepository
import io.novafoundation.nova.common.di.viewmodel.ViewModelKey
import io.novafoundation.nova.common.di.viewmodel.ViewModelModule
import io.novafoundation.nova.common.utils.sequrity.AutomaticInteractionGate
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_ahm_api.domain.ChainMigrationDetailsSelectToShowUseCase
import io.novafoundation.nova.feature_push_notifications.domain.interactor.WelcomePushNotificationsInteractor
import io.novafoundation.nova.feature_versions_api.domain.UpdateNotificationsInteractor

@Module(
    includes = [
        ViewModelModule::class
    ]
)
class MainFragmentModule {

    @Provides
    @IntoMap
    @ViewModelKey(MainViewModel::class)
    fun provideViewModel(
        swapContinuationIndicator: SwapContinuationIndicator,
        updateNotificationsInteractor: UpdateNotificationsInteractor,
        automaticInteractionGate: AutomaticInteractionGate,
        welcomePushNotificationsInteractor: WelcomePushNotificationsInteractor,
        chainMigrationDetailsSelectToShowUseCase: ChainMigrationDetailsSelectToShowUseCase,
        legalConsentRepository: LegalConsentRepository,
        accountRepository: AccountRepository,
        rootRouter: RootRouter,
        analyticsService: AnalyticsService
    ): ViewModel {
        return MainViewModel(
            swapContinuationIndicator = swapContinuationIndicator,
            updateNotificationsInteractor = updateNotificationsInteractor,
            automaticInteractionGate = automaticInteractionGate,
            welcomePushNotificationsInteractor = welcomePushNotificationsInteractor,
            legalConsentRepository = legalConsentRepository,
            accountRepository = accountRepository,
            rootRouter = rootRouter,
            chainMigrationDetailsSelectToShowUseCase = chainMigrationDetailsSelectToShowUseCase,
            analyticsService = analyticsService,
        )
    }

    @Provides
    fun provideViewModelCreator(
        activity: FragmentActivity,
        viewModelFactory: ViewModelProvider.Factory
    ): MainViewModel {
        return ViewModelProvider(activity, viewModelFactory).get(MainViewModel::class.java)
    }
}
