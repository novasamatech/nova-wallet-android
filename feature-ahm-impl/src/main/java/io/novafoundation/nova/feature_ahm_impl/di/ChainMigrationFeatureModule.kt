package io.novafoundation.nova.feature_ahm_impl.di

import dagger.Module
import dagger.Provides
import io.novafoundation.nova.common.data.network.NetworkApiCreator
import io.novafoundation.nova.common.data.repository.ToggleFeatureRepository
import io.novafoundation.nova.common.di.scope.FeatureScope
import io.novafoundation.nova.feature_ahm_api.data.repository.MigrationInfoRepository
import io.novafoundation.nova.feature_ahm_impl.data.config.ChainMigrationConfigApi
import io.novafoundation.nova.feature_ahm_impl.data.repository.RealMigrationInfoRepository
import io.novafoundation.nova.feature_ahm_impl.di.modules.DeepLinkModule
import io.novafoundation.nova.feature_ahm_api.domain.ChainMigrationInfoUseCase
import io.novafoundation.nova.feature_ahm_impl.domain.ChainMigrationDetailsInteractor
import io.novafoundation.nova.feature_ahm_impl.domain.RealChainMigrationInfoUseCase
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.repository.ChainStateRepository

@Module(
    includes = [DeepLinkModule::class]
)
class ChainMigrationFeatureModule {

    @Provides
    @FeatureScope
    fun provideChainMigrationConfigApi(
        apiCreator: NetworkApiCreator
    ): ChainMigrationConfigApi {
        return apiCreator.create(ChainMigrationConfigApi::class.java)
    }

    @Provides
    @FeatureScope
    fun provideMigrationInfoRepository(
        api: ChainMigrationConfigApi
    ): MigrationInfoRepository {
        return RealMigrationInfoRepository(api)
    }

    @Provides
    @FeatureScope
    fun provideChainMigrationDetailsInteractor(
        chainRegistry: ChainRegistry,
        migrationInfoRepository: MigrationInfoRepository
    ): ChainMigrationDetailsInteractor {
        return ChainMigrationDetailsInteractor(
            chainRegistry,
            migrationInfoRepository
        )
    }

    @Provides
    @FeatureScope
    fun provideAssetMigrationUseCase(
        migrationInfoRepository: MigrationInfoRepository,
        toggleFeatureRepository: ToggleFeatureRepository,
        chainRegistry: ChainRegistry,
        chainStateRepository: ChainStateRepository
    ): ChainMigrationInfoUseCase {
        return RealChainMigrationInfoUseCase(
            migrationInfoRepository,
            toggleFeatureRepository,
            chainRegistry,
            chainStateRepository
        )
    }
}
