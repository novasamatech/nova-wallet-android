package io.novafoundation.nova.feature_swap_impl.presentation.confirmation

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.presenatation.account.wallet.WalletModel
import io.novafoundation.nova.feature_account_api.presenatation.account.wallet.WalletUiUseCase
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`

class SwapReviewRecipientTest {

    private val registry = mock(ChainRegistry::class.java)

    private val wallet = mock(MetaAccount::class.java)

    private val walletUiUseCase = mock(WalletUiUseCase::class.java)

    private val walletModel = WalletModel(metaId = 7L, name = "Main wallet", icon = null)

    private val resourceManager = mock(ResourceManager::class.java)

    private val receiveChain = mock(Chain::class.java)

    private val receiveAsset = mock(Chain.Asset::class.java)

    private val quote = mock(SwapQuote::class.java)

    @Test
    fun `review shows the paying wallet and its address on the receiving network`() = runBlocking {
        prepareExternalQuote()
        val accountId = ByteArray(32) { it.toByte() }
        `when`(wallet.accountIdIn(receiveChain)).thenReturn(accountId)

        val recipient = reviewRecipient() as SwapReviewRecipientModel.Available
        val card = requireNotNull(recipient.card)
        val address = receiveChain.addressOf(accountId)
        assertEquals("Receive on Bittensor", card.networkTitle)
        assertEquals("network-icon", card.networkIcon)
        assertSame(walletModel, card.wallet)
        assertEquals(address, card.address)
        assertEquals("${address.take(4)}...${address.takeLast(4)}", card.addressLabel.toString())
    }

    @Test
    fun `missing account keeps the card and blocks review without a substitute address`() = runBlocking {
        prepareExternalQuote()
        `when`(resourceManager.getString(R.string.account_chain_not_found, "Bittensor")).thenReturn("No account on Bittensor")

        val recipient = reviewRecipient() as SwapReviewRecipientModel.Unavailable
        assertNull(requireNotNull(recipient.card).address)
        assertEquals("No account on Bittensor", recipient.reason)
    }

    @Test
    fun `a different selected wallet blocks review without replacing the recipient`() = runBlocking {
        prepareExternalQuote()
        `when`(wallet.accountIdIn(receiveChain)).thenReturn(ByteArray(32))
        `when`(resourceManager.getString(R.string.swap_review_wallet_changed)).thenReturn("Wallet changed")

        val recipient = reviewRecipient(selectedWalletId = 8L) as SwapReviewRecipientModel.Unavailable
        assertSame(walletModel, requireNotNull(recipient.card).wallet)
        assertEquals("Wallet changed", recipient.reason)
    }

    @Test
    fun `on-chain review has no recipient card`() = runBlocking {
        `when`(quote.hasExternalStep).thenReturn(false)

        assertEquals(SwapReviewRecipientModel.Hidden, reviewRecipient())
        verifyNoMoreInteractions(registry, wallet, walletUiUseCase)
    }

    private suspend fun reviewRecipient(selectedWalletId: Long = 7L) = quote.reviewRecipient(
        payingWallet = wallet,
        selectedWalletId = selectedWalletId,
        chainRegistry = registry,
        walletUiUseCase = walletUiUseCase,
        resourceManager = resourceManager
    )

    private suspend fun prepareExternalQuote() {
        `when`(wallet.id).thenReturn(7L)
        `when`(walletUiUseCase.walletUiFor(wallet)).thenReturn(walletModel)
        `when`(receiveChain.name).thenReturn("Bittensor")
        `when`(receiveChain.icon).thenReturn("network-icon")
        `when`(receiveChain.addressPrefix).thenReturn(42)
        `when`(resourceManager.getString(R.string.swap_receive_on_network, "Bittensor")).thenReturn("Receive on Bittensor")
        `when`(receiveAsset.chainId).thenReturn("receive")
        `when`(registry.getChain("receive")).thenReturn(receiveChain)
        `when`(quote.assetOut).thenReturn(receiveAsset)
        `when`(quote.hasExternalStep).thenReturn(true)
    }
}
