package io.novafoundation.nova.feature_swap_impl.di

import io.novafoundation.nova.feature_currency_api.di.CurrencyFeatureApi
import io.novafoundation.nova.feature_swap_api.presentation.navigation.SwapTokenSelectionCommunicator
import io.novafoundation.nova.analytics.di.AnalyticsFeatureApi
import io.novafoundation.nova.common.di.FeatureApiHolder
import io.novafoundation.nova.common.di.FeatureContainer
import io.novafoundation.nova.common.di.scope.ApplicationScope
import io.novafoundation.nova.core_db.di.DbApi
import io.novafoundation.nova.feature_account_api.di.AccountFeatureApi
import io.novafoundation.nova.feature_buy_api.di.BuyFeatureApi
import io.novafoundation.nova.feature_swap_api.presentation.navigation.SlippageSettingsCommunicator
import io.novafoundation.nova.feature_swap_core_api.di.SwapCoreApi
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.history.filters.SwapHistoryFiltersCommunicator
import io.novafoundation.nova.feature_wallet_api.di.WalletFeatureApi
import io.novafoundation.nova.feature_xcm_api.di.XcmFeatureApi
import io.novafoundation.nova.runtime.di.RuntimeApi
import io.novafoundation.nova.infrastructure.di.InfrastructureApi
import javax.inject.Inject

@ApplicationScope
class SwapFeatureHolder @Inject constructor(
    featureContainer: FeatureContainer,
    private val router: SwapRouter,
    private val swapHistoryFiltersCommunicator: SwapHistoryFiltersCommunicator,
    private val slippageSettingsCommunicator: SlippageSettingsCommunicator,
    private val swapTokenSelectionCommunicator: SwapTokenSelectionCommunicator,
) : FeatureApiHolder(featureContainer) {

    override fun initializeDependencies(): Any {
        val accountFeatureDependencies = DaggerSwapFeatureComponent_SwapFeatureDependenciesComponent.builder()
            .commonApi(commonApi())
            .analyticsFeatureApi(getFeature(AnalyticsFeatureApi::class.java))
            .infrastructureApi(getFeature(InfrastructureApi::class.java))
            .dbApi(getFeature(DbApi::class.java))
            .runtimeApi(getFeature(RuntimeApi::class.java))
            .swapCoreApi(getFeature(SwapCoreApi::class.java))
            .walletFeatureApi(getFeature(WalletFeatureApi::class.java))
            .currencyFeatureApi(getFeature(CurrencyFeatureApi::class.java))
            .accountFeatureApi(getFeature(AccountFeatureApi::class.java))
            .buyFeatureApi(getFeature(BuyFeatureApi::class.java))
            .xcmFeatureApi(getFeature(XcmFeatureApi::class.java))
            .build()

        return DaggerSwapFeatureComponent.factory()
            .create(
                deps = accountFeatureDependencies,
                router = router,
                swapHistoryFiltersCommunicator = swapHistoryFiltersCommunicator,
                slippageSettingsCommunicator = slippageSettingsCommunicator,
                swapTokenSelectionCommunicator = swapTokenSelectionCommunicator,
            )
    }
}
