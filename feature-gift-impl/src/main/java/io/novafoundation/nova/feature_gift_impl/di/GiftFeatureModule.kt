package io.novafoundation.nova.feature_gift_impl.di

import io.novafoundation.nova.feature_gift_impl.domain.IsGiftSpentUseCase
import dagger.Module
import dagger.Provides
import io.novafoundation.nova.common.data.memory.ComputationalCache
import io.novafoundation.nova.common.data.secrets.v2.SecretStoreV2
import io.novafoundation.nova.common.data.storage.encrypt.EncryptedPreferences
import io.novafoundation.nova.common.di.scope.FeatureScope
import io.novafoundation.nova.core_db.dao.GiftsDao
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentProviderRegistry
import io.novafoundation.nova.feature_account_api.data.fee.capability.CustomFeeCapabilityFacade
import io.novafoundation.nova.feature_account_api.data.repository.CreateSecretsRepository
import io.novafoundation.nova.feature_account_api.domain.account.common.EncryptionDefaults
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.interfaces.CreateGiftMetaAccountUseCase
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_gift_api.domain.GiftsAccountSupportedUseCase
import io.novafoundation.nova.feature_gift_api.domain.AvailableGiftAssetsUseCase
import io.novafoundation.nova.feature_gift_impl.data.GiftSecretsRepository
import io.novafoundation.nova.feature_gift_impl.data.GiftsRepository
import io.novafoundation.nova.feature_gift_impl.data.RealGiftSecretsRepository
import io.novafoundation.nova.feature_gift_impl.data.RealGiftsRepository
import io.novafoundation.nova.feature_gift_impl.domain.ClaimGiftInteractor
import io.novafoundation.nova.feature_gift_impl.domain.GiftsInteractor
import io.novafoundation.nova.feature_gift_impl.domain.RealGiftsInteractor
import io.novafoundation.nova.feature_gift_impl.domain.RealCreateGiftInteractor
import io.novafoundation.nova.feature_gift_impl.domain.CreateGiftInteractor
import io.novafoundation.nova.feature_gift_impl.domain.GiftSecretsUseCase
import io.novafoundation.nova.feature_gift_impl.domain.RealGiftsAccountSupportedUseCase
import io.novafoundation.nova.feature_gift_impl.domain.RealAvailableGiftAssetsUseCase
import io.novafoundation.nova.feature_gift_impl.domain.RealClaimGiftInteractor
import io.novafoundation.nova.feature_gift_impl.domain.RealShareGiftInteractor
import io.novafoundation.nova.feature_gift_impl.domain.ShareGiftInteractor
import io.novafoundation.nova.feature_gift_impl.presentation.amount.GiftMinAmountProviderFactory
import io.novafoundation.nova.feature_gift_impl.presentation.common.PackingGiftAnimationFactory
import io.novafoundation.nova.feature_gift_impl.presentation.common.UnpackingGiftAnimationFactory
import io.novafoundation.nova.feature_gift_impl.presentation.common.claim.ClaimGiftMixinFactory
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.domain.SendUseCase
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.WalletRepository
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry

@Module()
class GiftFeatureModule {

    @Provides
    @FeatureScope
    fun providesGiftsRepository(
        giftsDao: GiftsDao
    ): GiftsRepository {
        return RealGiftsRepository(giftsDao)
    }

    @Provides
    @FeatureScope
    fun providesGiftsInteractor(
        isGiftSpentUseCase: IsGiftSpentUseCase,
        repository: GiftsRepository,
        assetSourceRegistry: AssetSourceRegistry,
        chainRegistry: ChainRegistry,
        selectedAccountUseCase: SelectedAccountUseCase,
        walletRepository: WalletRepository,
        giftSecretsRepository: GiftSecretsRepository,
        accountRepository: AccountRepository
    ): GiftsInteractor {
        return RealGiftsInteractor(
            isGiftSpentUseCase = isGiftSpentUseCase,
            giftsRepository = repository,
            assetSourceRegistry = assetSourceRegistry,
            chainRegistry = chainRegistry,
            selectedAccountUseCase = selectedAccountUseCase,
            walletRepository = walletRepository,
            giftSecrets = giftSecretsRepository,
            accounts = accountRepository
        )
    }

    @Provides
    @FeatureScope
    fun providesGiftSecretsRepository(encryptedPreferences: EncryptedPreferences): GiftSecretsRepository {
        return RealGiftSecretsRepository(encryptedPreferences)
    }

    @Provides
    @FeatureScope
    fun provideSelectGiftAmountInteractor(
        assetSourceRegistry: AssetSourceRegistry,
        chainRegistry: ChainRegistry,
        giftSecretsRepository: GiftSecretsRepository,
        giftsRepository: GiftsRepository,
        sendUseCase: SendUseCase,
        giftSecretsUseCase: GiftSecretsUseCase
    ): CreateGiftInteractor {
        return RealCreateGiftInteractor(
            assetSourceRegistry,
            chainRegistry,
            giftSecretsRepository,
            giftsRepository,
            sendUseCase,
            giftSecretsUseCase
        )
    }

    @Provides
    @FeatureScope
    fun provideGiftMinAmountProviderFactory(
        createGiftInteractor: CreateGiftInteractor
    ): GiftMinAmountProviderFactory {
        return GiftMinAmountProviderFactory(createGiftInteractor)
    }

    @Provides
    @FeatureScope
    fun providesShareGiftInteractor(
        giftsRepository: GiftsRepository,
        giftSecretsRepository: GiftSecretsRepository
    ): ShareGiftInteractor {
        return RealShareGiftInteractor(giftsRepository, giftSecretsRepository)
    }

    @Provides
    @FeatureScope
    fun providesPackingGiftAnimationFactory(): PackingGiftAnimationFactory {
        return PackingGiftAnimationFactory()
    }

    @Provides
    @FeatureScope
    fun providesUnpackingGiftAnimationFactory(): UnpackingGiftAnimationFactory {
        return UnpackingGiftAnimationFactory()
    }

    @Provides
    @FeatureScope
    fun provideClaimGiftInteractor(
        isGiftSpentUseCase: IsGiftSpentUseCase,
        giftSecretsUseCase: GiftSecretsUseCase,
        chainRegistry: ChainRegistry,
        assetSourceRegistry: AssetSourceRegistry,
        sendUseCase: SendUseCase,
        walletRepository: WalletRepository,
        createGiftMetaAccountUseCase: CreateGiftMetaAccountUseCase,
        secretStoreV2: SecretStoreV2,
        accountRepository: AccountRepository
    ): ClaimGiftInteractor {
        return RealClaimGiftInteractor(
            isGiftSpentUseCase = isGiftSpentUseCase,
            giftSecretsUseCase = giftSecretsUseCase,
            chainRegistry = chainRegistry,
            assetSourceRegistry = assetSourceRegistry,
            sendUseCase = sendUseCase,
            walletRepository = walletRepository,
            createGiftMetaAccountUseCase = createGiftMetaAccountUseCase,
            secretStoreV2 = secretStoreV2,
            accountRepository = accountRepository
        )
    }

    @Provides
    @FeatureScope
    fun provideGiftSecretsUseCase(
        createSecretsRepository: CreateSecretsRepository,
        encryptionDefaults: EncryptionDefaults
    ): GiftSecretsUseCase {
        return GiftSecretsUseCase(
            createSecretsRepository,
            encryptionDefaults
        )
    }

    @Provides
    @FeatureScope
    fun provideClaimGiftMixinFactory(claimGiftInteractor: ClaimGiftInteractor) = ClaimGiftMixinFactory(claimGiftInteractor)

    @Provides
    @FeatureScope
    fun provideAvailableGiftAssetsUseCase(
        chainRegistry: ChainRegistry,
        computationalCache: ComputationalCache,
        feePaymentRegistry: FeePaymentProviderRegistry,
        feePaymentFacade: CustomFeeCapabilityFacade,
        assetSourceRegistry: AssetSourceRegistry,
    ): AvailableGiftAssetsUseCase {
        return RealAvailableGiftAssetsUseCase(
            chainRegistry,
            computationalCache,
            feePaymentRegistry,
            feePaymentFacade,
            assetSourceRegistry
        )
    }

    @Provides
    @FeatureScope
    fun provideAreGiftsSupportedUseCase(selectedAccountUseCase: SelectedAccountUseCase): GiftsAccountSupportedUseCase {
        return RealGiftsAccountSupportedUseCase(selectedAccountUseCase)
    }
}
