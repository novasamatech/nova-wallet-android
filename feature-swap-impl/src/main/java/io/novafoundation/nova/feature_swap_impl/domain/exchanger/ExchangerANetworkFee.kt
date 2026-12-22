package io.novafoundation.nova.feature_swap_impl.domain.exchanger

import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.math.BigDecimal

/** Included in the quote. The provider can report fractions of the asset's smallest on-chain unit. */
data class ExchangerANetworkFee(
    val chainAsset: Chain.Asset,
    val decimalAmount: BigDecimal,
)
