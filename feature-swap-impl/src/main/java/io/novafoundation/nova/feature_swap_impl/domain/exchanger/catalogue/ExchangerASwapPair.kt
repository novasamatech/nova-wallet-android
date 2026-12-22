package io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue

import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain

/** A candidate direction. The provider confirms availability for the requested amount at quote time. */
data class ExchangerASwapPair(
    val assetIn: Chain.Asset,
    val assetOut: Chain.Asset,
    val remoteAssetInId: Int,
    val remoteAssetOutId: Int,
)
