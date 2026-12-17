package io.novafoundation.nova.feature_wallet_api.data.network.crosschain

import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance

sealed interface CrossChainTransferArrival {

    val blockHash: String

    data class Received(val amount: Balance, override val blockHash: String) : CrossChainTransferArrival

    data class Failed(override val blockHash: String) : CrossChainTransferArrival
}
