package io.novafoundation.nova.feature_swap_impl.data.network.blockhain.updaters

import io.novafoundation.nova.common.utils.inBackground
import io.novafoundation.nova.core.updater.UpdateSystem
import io.novafoundation.nova.core.updater.Updater
import io.novafoundation.nova.feature_account_api.domain.updaters.ChainUpdateScope
import io.novafoundation.nova.feature_swap_api.presentation.state.SwapSettingsState
import io.novafoundation.nova.feature_wallet_api.domain.updater.AccountInfoUpdater
import io.novafoundation.nova.feature_wallet_api.domain.updater.AccountInfoUpdaterFactory
import io.novafoundation.nova.runtime.ethereum.StorageSharedRequestsBuilderFactory
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.ChainWithAsset
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.network.updaters.ChainUpdaterGroupUpdateSystem
import io.novafoundation.nova.runtime.state.SelectedAssetOptionSharedState
import io.novafoundation.nova.runtime.state.SupportedAssetOption
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

class SwapUpdateSystemFactory(
    private val chainRegistry: ChainRegistry,
    private val storageSharedRequestsBuilderFactory: StorageSharedRequestsBuilderFactory,
    private val accountInfoUpdaterFactory: AccountInfoUpdaterFactory
) {

    fun create(swapSettingsState: SwapSettingsState): UpdateSystem {
        return object : ChainUpdaterGroupUpdateSystem(
            chainRegistry = chainRegistry,
            storageSharedRequestsBuilderFactory = storageSharedRequestsBuilderFactory
        ) {

            @OptIn(ExperimentalCoroutinesApi::class)
            override fun start(): Flow<Updater.SideEffect> {
                return swapSettingsState.selectedOption
                    .map { it.assetIn }
                    .distinctUntilChangedBy { it?.fullId }
                    .flatMapLatest { asset ->
                        if (asset == null) return@flatMapLatest emptyFlow()

                        val chain = chainRegistry.getChain(asset.chainId)
                        if (!chain.hasSubstrateRuntime) return@flatMapLatest emptyFlow()

                        runUpdaters(chain, listOf(accountInfoUpdater(chain, asset)))
                    }
                    .inBackground()
            }
        }
    }

    private fun accountInfoUpdater(chain: Chain, asset: Chain.Asset): AccountInfoUpdater {
        // The updater reads the chain id again when subscribing. Keep it bound to this selection.
        val sharedState = object : SelectedAssetOptionSharedState<Unit> {
            override val selectedOption = flowOf(SupportedAssetOption(ChainWithAsset(chain = chain, asset = asset)))
        }

        return accountInfoUpdaterFactory.create(
            chainUpdateScope = ChainUpdateScope(flowOf(chain)),
            sharedState = sharedState
        )
    }
}
