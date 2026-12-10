package io.novafoundation.nova.feature_account_api.data.ethereum.transaction

import java.math.BigInteger

sealed interface EvmTransferOutcome {

    data class Included(
        val successful: Boolean,
        val fee: BigInteger?,
        val blockHash: String?,
        val blockNumber: BigInteger?
    ) : EvmTransferOutcome

    data object Dropped : EvmTransferOutcome
}
