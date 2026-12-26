package io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue

import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAAssetsRepository
import io.novafoundation.nova.runtime.ext.fullId

class RealExchangerACatalogue(
    private val assetsRepository: ExchangerAAssetsRepository
) : ExchangerACatalogue {

    override suspend fun availablePairs(): List<ExchangerASwapPair> {
        val assets = assetsRepository.assets()
        val payAssets = assets.filter { it.canSend }
        val receiveAssets = assets.filter { it.canReceive }

        return buildList {
            for (pay in payAssets) {
                for (receive in receiveAssets) {
                    if (pay.chainAsset.fullId == receive.chainAsset.fullId) continue

                    val pair = ExchangerASwapPair(
                        assetIn = pay.chainAsset,
                        assetOut = receive.chainAsset,
                        remoteAssetInId = pay.remoteAssetId,
                        remoteAssetOutId = receive.remoteAssetId,
                    )
                    add(pair)
                }
            }
        }
    }
}
