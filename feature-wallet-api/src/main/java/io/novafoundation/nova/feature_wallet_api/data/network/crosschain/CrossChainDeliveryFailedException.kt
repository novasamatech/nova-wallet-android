package io.novafoundation.nova.feature_wallet_api.data.network.crosschain

/** The sending chain executed the transfer but the receiving chain reported message failure. */
class CrossChainDeliveryFailedException : IllegalStateException("The XCM message failed on the destination chain")
