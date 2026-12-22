package io.novafoundation.nova.feature_swap_impl.di

import io.novafoundation.nova.common.data.storage.DebugSettings
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue.ExchangerACatalogue
import io.novafoundation.nova.feature_swap_impl.data.exchanger.DepositBlockApi
import com.google.gson.Gson
import dagger.Module
import dagger.Provides
import io.novafoundation.nova.common.data.network.NetworkApiCreator
import io.novafoundation.nova.common.di.scope.FeatureScope
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapExecutionTracking
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecutionTracker
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAApi
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderKeyCipher
import io.novafoundation.nova.infrastructure.crypto.AesGcmCipher
import io.novafoundation.nova.infrastructure.crypto.AndroidKeystoreAesKey
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAAssetsRepository
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAQuoteRepository
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerASource
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAAmountConstraints
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue.RealExchangerACatalogue
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.infrastructure.InfrastructureUrls
import io.novafoundation.nova.infrastructure.di.Attested

@Module
class ExchangerAModule {

    @Provides
    @FeatureScope
    fun provideDepositBlockApi(networkApiCreator: NetworkApiCreator): DepositBlockApi = networkApiCreator.create(DepositBlockApi::class.java)

    @Provides
    fun provideSwapExecutionTracking(tracker: ExternalSwapExecutionTracker): SwapExecutionTracking = tracker

    @Provides
    @FeatureScope
    fun provideExchangerAAssetsRepository(source: ExchangerASource, chainRegistry: ChainRegistry): ExchangerAAssetsRepository {
        return ExchangerAAssetsRepository(source, chainRegistry)
    }

    @Provides
    @FeatureScope
    fun provideExchangerACatalogue(assetsRepository: ExchangerAAssetsRepository): ExchangerACatalogue {
        return RealExchangerACatalogue(assetsRepository)
    }

    @Provides
    @FeatureScope
    fun provideExchangerAAmountConstraints(): ExchangerAAmountConstraints {
        return ExchangerAAmountConstraints()
    }

    @Provides
    @FeatureScope
    fun provideExchangerAQuoteRepository(
        source: ExchangerASource,
        amountConstraints: ExchangerAAmountConstraints,
        debugSettings: DebugSettings,
    ): ExchangerAQuoteRepository {
        return ExchangerAQuoteRepository(source = source, amountConstraints = amountConstraints, debugSettings = debugSettings)
    }

    @Provides
    @FeatureScope
    fun provideExchangerAOrderKeyCipher(): ExchangerAOrderKeyCipher {
        val key = AndroidKeystoreAesKey("nova.exchanger-a.order-key.v1")
        val cipher = AesGcmCipher(key)
        return ExchangerAOrderKeyCipher(cipher)
    }

    @Provides
    @FeatureScope
    fun provideExchangerAApi(@Attested networkApiCreator: NetworkApiCreator): ExchangerAApi {
        return networkApiCreator.create(ExchangerAApi::class.java)
    }

    @Provides
    @FeatureScope
    fun provideExchangerASource(api: ExchangerAApi, infrastructureUrls: InfrastructureUrls, gson: Gson): ExchangerASource {
        return ExchangerASource(api, infrastructureUrls, gson)
    }
}
