package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAAsset
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.enabledChainById
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.io.IOException

class ExchangerAAssetsRepository(
    private val source: ExchangerASource,
    private val chainRegistry: ChainRegistry
) {

    @Throws(IOException::class)
    suspend fun assets(): List<ExchangerAAsset> {
        val remoteAssets = source.assets()
        val chains = chainRegistry.enabledChainById()

        return remoteAssets.mapNotNull { remote ->
            val chainId = remote.chainId ?: throw IOException("Missing Exchanger A chainId")
            val assetId = remote.assetId ?: throw IOException("Missing Exchanger A assetId")
            val canSend = remote.send ?: throw IOException("Missing Exchanger A send flag")
            val canReceive = remote.receive ?: throw IOException("Missing Exchanger A receive flag")
            val chain = chains[chainId] ?: return@mapNotNull null
            val chainAsset = chain.resolveAsset(assetId, remote.tokenId) ?: return@mapNotNull null

            ExchangerAAsset(chainAsset = chainAsset, remoteAssetId = assetId, canSend = canSend, canReceive = canReceive)
        }
    }

    private fun Chain.resolveAsset(assetId: Int, tokenId: String?): Chain.Asset? {
        if (!isEthereumBased || tokenId == null) return assetsById[assetId]

        return assets.singleOrNull { asset ->
            val type = asset.type
            type is Chain.Asset.Type.EvmErc20 && type.contractAddress.equals(tokenId, ignoreCase = true)
        }
    }
}
