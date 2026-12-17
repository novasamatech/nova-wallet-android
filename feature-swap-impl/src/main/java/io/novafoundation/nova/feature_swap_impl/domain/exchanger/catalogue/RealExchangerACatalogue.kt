package io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue

import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAAssetsRepository
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain

class RealExchangerACatalogue(
    private val assetsRepository: ExchangerAAssetsRepository
) : ExchangerACatalogue {

    override suspend fun availablePairs(): List<ExchangerASwapPair> {
        val assets = assetsRepository.assets()
        val payAssets = assets.filter { it.canSend && it.chainAsset.supportsDeposit() }
        val receiveAssets = assets.filter { it.canReceive }

        return buildList {
            for (pay in payAssets) {
                for (receive in receiveAssets) {
                    if (pay.chainAsset.fullId == receive.chainAsset.fullId) continue

                    add(ExchangerASwapPair(assetIn = pay.chainAsset, assetOut = receive.chainAsset))
                }
            }
        }
    }

    // TODO(NW-2486): Enable EVM deposits once signed hashes can be persisted before broadcast and reconciled after restart.
    private fun Chain.Asset.supportsDeposit(): Boolean = type != Chain.Asset.Type.EvmNative && type !is Chain.Asset.Type.EvmErc20
}
