package io.novafoundation.nova.feature_account_api.data.ethereum.transaction

import java.math.BigInteger

sealed interface EvmTransferOutcome {

    data class Included(
        val successful: Boolean,
        val fee: BigInteger?,
        val blockHash: String?,
        val blockNumber: BigInteger?
    ) : EvmTransferOutcome

    /** Another transaction used this nonce, so the tracked one has no receipt. */
    data class Dropped(val nonce: BigInteger) : EvmTransferOutcome
}
