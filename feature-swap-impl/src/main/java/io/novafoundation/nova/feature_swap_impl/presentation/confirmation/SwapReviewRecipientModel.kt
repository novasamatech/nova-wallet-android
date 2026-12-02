package io.novafoundation.nova.feature_swap_impl.presentation.confirmation

import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.domain.model.addressIn
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry

internal sealed class SwapReviewRecipientModel {

    data object Hidden : SwapReviewRecipientModel()

    data class Available(val networkName: String, val address: String) : SwapReviewRecipientModel()

    data class MissingAccount(val networkName: String) : SwapReviewRecipientModel()
}

internal suspend fun SwapQuote.reviewRecipient(payingWallet: MetaAccount, chainRegistry: ChainRegistry): SwapReviewRecipientModel {
    if (!hasExternalStep) return SwapReviewRecipientModel.Hidden

    val receiveChain = chainRegistry.getChain(assetOut.chainId)
    val address = payingWallet.addressIn(receiveChain) ?: return SwapReviewRecipientModel.MissingAccount(receiveChain.name)
    return SwapReviewRecipientModel.Available(receiveChain.name, address)
}
