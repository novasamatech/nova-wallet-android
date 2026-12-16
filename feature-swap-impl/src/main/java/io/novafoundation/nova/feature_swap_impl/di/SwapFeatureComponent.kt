package io.novafoundation.nova.feature_swap_impl.di

import io.novafoundation.nova.feature_currency_api.di.CurrencyFeatureApi
import io.novafoundation.nova.feature_swap_api.presentation.navigation.SwapTokenSelectionCommunicator
import dagger.BindsInstance
import dagger.Component
import io.novafoundation.nova.analytics.di.AnalyticsFeatureApi
import io.novafoundation.nova.common.di.CommonApi
import io.novafoundation.nova.common.di.scope.FeatureScope
import io.novafoundation.nova.core_db.di.DbApi
import io.novafoundation.nova.feature_account_api.di.AccountFeatureApi
import io.novafoundation.nova.feature_buy_api.di.BuyFeatureApi
import io.novafoundation.nova.feature_swap_api.di.SwapFeatureApi
import io.novafoundation.nova.feature_swap_api.presentation.navigation.SlippageSettingsCommunicator
import io.novafoundation.nova.feature_swap_core_api.di.SwapCoreApi
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.confirmation.di.SwapConfirmationComponent
import io.novafoundation.nova.feature_swap_impl.presentation.execution.di.SwapExecutionComponent
import io.novafoundation.nova.feature_swap_impl.presentation.fee.di.SwapFeeComponent
import io.novafoundation.nova.feature_swap_impl.presentation.history.filters.SwapHistoryFiltersCommunicator
import io.novafoundation.nova.feature_swap_impl.presentation.history.filters.di.SwapHistoryFiltersComponent
import io.novafoundation.nova.feature_swap_impl.presentation.history.di.SwapHistoryComponent
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.di.SwapHistoryDetailsComponent
import io.novafoundation.nova.feature_swap_impl.presentation.main.di.SwapMainSettingsComponent
import io.novafoundation.nova.feature_swap_impl.presentation.options.di.SwapOptionsComponent
import io.novafoundation.nova.feature_swap_impl.presentation.route.di.SwapRouteComponent
import io.novafoundation.nova.feature_wallet_api.di.WalletFeatureApi
import io.novafoundation.nova.feature_xcm_api.di.XcmFeatureApi
import io.novafoundation.nova.runtime.di.RuntimeApi
import io.novafoundation.nova.infrastructure.di.InfrastructureApi

@Component(
    dependencies = [
        SwapFeatureDependencies::class,
    ],
    modules = [
        SwapFeatureModule::class,
        ExchangerAModule::class,
    ]
)
@FeatureScope
interface SwapFeatureComponent : SwapFeatureApi {

    fun swapMainSettings(): SwapMainSettingsComponent.Factory

    fun swapConfirmation(): SwapConfirmationComponent.Factory

    fun swapOptions(): SwapOptionsComponent.Factory

    fun swapRoute(): SwapRouteComponent.Factory

    fun swapFee(): SwapFeeComponent.Factory

    fun swapHistoryFilters(): SwapHistoryFiltersComponent.Factory

    fun swapHistory(): SwapHistoryComponent.Factory

    fun swapHistoryDetails(): SwapHistoryDetailsComponent.Factory

    fun swapExecution(): SwapExecutionComponent.Factory

    @Component.Factory
    interface Factory {

        fun create(
            deps: SwapFeatureDependencies,
            @BindsInstance router: SwapRouter,
            @BindsInstance swapHistoryFiltersCommunicator: SwapHistoryFiltersCommunicator,
            @BindsInstance slippageSettingsCommunicator: SlippageSettingsCommunicator,
            @BindsInstance swapTokenSelectionCommunicator: SwapTokenSelectionCommunicator,
        ): SwapFeatureComponent
    }

    @Component(
        dependencies = [
            AnalyticsFeatureApi::class,
            InfrastructureApi::class,
            CommonApi::class,
            RuntimeApi::class,
            WalletFeatureApi::class,
            CurrencyFeatureApi::class,
            AccountFeatureApi::class,
            BuyFeatureApi::class,
            DbApi::class,
            SwapCoreApi::class,
            XcmFeatureApi::class,
        ]
    )
    interface SwapFeatureDependenciesComponent : SwapFeatureDependencies
}
