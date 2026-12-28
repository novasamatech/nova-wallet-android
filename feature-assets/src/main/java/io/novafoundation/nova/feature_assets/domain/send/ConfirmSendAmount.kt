package io.novafoundation.nova.feature_assets.domain.send

import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_assets.domain.send.model.TransferFee
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.math.BigDecimal

internal fun TransferFee.amountForConfirmation(
    requested: BigDecimal,
    transferable: BigDecimal,
    asset: Chain.Asset,
    nativeMax: Boolean
): BigDecimal {
    if (!nativeMax || asset.type != Chain.Asset.Type.EvmNative || originFee.submissionFee !is EvmFee) return requested

    val available = transferable - asset.amountFromPlanks(maxAmountDeductionFor(asset))
    return available.coerceIn(BigDecimal.ZERO, requested)
}
