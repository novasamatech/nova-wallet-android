package io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.realtime.substrate

import io.novafoundation.nova.common.data.network.runtime.binding.bindNumber
import io.novafoundation.nova.common.utils.Modules
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.assetTxFeePaidEvent
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.findEvent
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.findEvents
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.GenericEvent

/**
 * A custom fee is exchanged before the trade and its unused portion can be exchanged back afterwards.
 * Older runtimes report these exchanges as `SwapExecuted` too, current ones report them as `SwapCreditExecuted`.
 */
fun List<GenericEvent.Instance>.assetConversionSwapAmounts(
    hasAssetFee: Boolean = assetTxFeePaidEvent() != null,
): Pair<Balance, Balance>? {
    val swaps = findEvents(Modules.ASSET_CONVERSION, "SwapExecuted")
    val feeExchangeListedAsSwap = hasAssetFee && findEvent(Modules.ASSET_CONVERSION, "SwapCreditExecuted") == null
    val trade = swaps.singleOrNull() ?: swaps.getOrNull(1).takeIf { feeExchangeListedAsSwap }
    val (_, _, amountIn, amountOut) = trade?.arguments ?: return null
    return bindNumber(amountIn) to bindNumber(amountOut)
}
