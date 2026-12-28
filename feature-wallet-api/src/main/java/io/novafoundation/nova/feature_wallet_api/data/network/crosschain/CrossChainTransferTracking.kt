package io.novafoundation.nova.feature_wallet_api.data.network.crosschain

import java.math.BigInteger

/** Finalized destination block recorded before submission, then advanced only after inspecting its events. */
data class CrossChainTransferTracking(
    val destinationChainId: String,
    val nextBlock: BigInteger,
    val messageId: String?,
    val arrival: CrossChainTransferArrival? = null,
)
