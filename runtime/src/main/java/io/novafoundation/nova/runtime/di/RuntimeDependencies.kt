package io.novafoundation.nova.runtime.di

import android.content.Context
import com.google.gson.Gson
import io.novafoundation.nova.common.data.network.NetworkApiCreator
import io.novafoundation.nova.common.data.repository.AssetsIconModeRepository
import io.novafoundation.nova.common.data.storage.Preferences
import io.novafoundation.nova.common.interfaces.FileProvider
import io.novafoundation.nova.core_db.dao.ChainAssetDao
import io.novafoundation.nova.core_db.dao.ChainDao
import io.novafoundation.nova.core_db.dao.StorageDao
import io.novafoundation.nova.infrastructure.InfrastructureUrls
import io.novafoundation.nova.infrastructure.attestation.profile3.Profile3Authenticator
import io.novafoundation.nova.common.data.network.rpc.SocketServiceFactory
import io.novasama.substrate_sdk_android.wsrpc.SocketService

interface RuntimeDependencies {

    val infrastructureUrls: InfrastructureUrls

    val profile3Authenticator: Profile3Authenticator

    fun socketServiceFactory(): SocketServiceFactory

    fun networkApiCreator(): NetworkApiCreator

    fun socketServiceCreator(): SocketService

    fun gson(): Gson

    fun preferences(): Preferences

    fun fileProvider(): FileProvider

    fun context(): Context

    fun storageDao(): StorageDao

    fun chainDao(): ChainDao

    fun chainAssetDao(): ChainAssetDao

    fun assetsIconModeService(): AssetsIconModeRepository
}
