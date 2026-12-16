package io.novafoundation.nova.feature_swap_impl.presentation.confirmation

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.ellipsizeMiddle
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.domain.model.addressIn
import io.novafoundation.nova.feature_account_api.presenatation.account.wallet.WalletModel
import io.novafoundation.nova.feature_account_api.presenatation.account.wallet.WalletUiUseCase
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry

internal sealed class SwapReviewRecipientModel(val card: Card?) {

    data object Hidden : SwapReviewRecipientModel(null)

    class Available(card: Card) : SwapReviewRecipientModel(card)

    class Unavailable(card: Card, val reason: String) : SwapReviewRecipientModel(card)

    class Card(
        val networkTitle: String,
        val networkIcon: String?,
        val wallet: WalletModel,
        val address: String?,
    ) {
        val addressLabel = address?.ellipsizeMiddle(4)
    }
}

internal suspend fun SwapQuote.reviewRecipient(
    payingWallet: MetaAccount,
    selectedWalletId: Long,
    chainRegistry: ChainRegistry,
    walletUiUseCase: WalletUiUseCase,
    resourceManager: ResourceManager,
): SwapReviewRecipientModel {
    if (!hasExternalStep) return SwapReviewRecipientModel.Hidden

    val receiveChain = chainRegistry.getChain(assetOut.chainId)
    val address = payingWallet.addressIn(receiveChain)
    val card = SwapReviewRecipientModel.Card(
        networkTitle = resourceManager.getString(R.string.swap_receive_on_network, receiveChain.name),
        networkIcon = receiveChain.icon,
        wallet = walletUiUseCase.walletUiFor(payingWallet),
        address = address
    )

    return when {
        selectedWalletId != payingWallet.id -> SwapReviewRecipientModel.Unavailable(
            card = card,
            reason = resourceManager.getString(R.string.swap_review_wallet_changed)
        )
        address == null -> SwapReviewRecipientModel.Unavailable(
            card = card,
            reason = resourceManager.getString(R.string.account_chain_not_found, receiveChain.name)
        )
        else -> SwapReviewRecipientModel.Available(card)
    }
}
