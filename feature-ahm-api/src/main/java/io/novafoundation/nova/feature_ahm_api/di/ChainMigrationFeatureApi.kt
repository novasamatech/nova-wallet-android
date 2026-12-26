package io.novafoundation.nova.feature_ahm_api.di

import io.novafoundation.nova.feature_ahm_api.data.repository.MigrationInfoRepository
import io.novafoundation.nova.feature_ahm_api.di.deeplinks.ChainMigrationDeepLinks
import io.novafoundation.nova.feature_ahm_api.domain.ChainMigrationInfoUseCase

interface ChainMigrationFeatureApi {

    val chainMigrationInfoUseCase: ChainMigrationInfoUseCase

    val migrationInfoRepository: MigrationInfoRepository

    val chainMigrationDeepLinks: ChainMigrationDeepLinks
}
