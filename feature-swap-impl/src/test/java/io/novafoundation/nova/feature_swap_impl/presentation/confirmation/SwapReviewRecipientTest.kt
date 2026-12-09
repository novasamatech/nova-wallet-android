package io.novafoundation.nova.feature_swap_impl.presentation.confirmation

import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`

class SwapReviewRecipientTest {

    private val registry = mock(ChainRegistry::class.java)
    private val wallet = mock(MetaAccount::class.java)
    private val receiveChain = mock(Chain::class.java)
    private val receiveAsset = mock(Chain.Asset::class.java)
    private val quote = mock(SwapQuote::class.java)

    @Test
    fun `external review uses the paying wallets receiving chain account`() = runBlocking {
        prepareExternalQuote()
        val accountId = ByteArray(32) { it.toByte() }
        `when`(wallet.accountIdIn(receiveChain)).thenReturn(accountId)

        assertEquals(SwapReviewRecipientModel.Available("Bittensor", receiveChain.addressOf(accountId)), quote.reviewRecipient(wallet, registry))
    }

    @Test
    fun `missing receiving account keeps the external card without a substitute address`() = runBlocking {
        prepareExternalQuote()

        assertEquals(SwapReviewRecipientModel.MissingAccount("Bittensor"), quote.reviewRecipient(wallet, registry))
    }

    @Test
    fun `on-chain review has no recipient card`() = runBlocking {
        `when`(quote.hasExternalStep).thenReturn(false)

        assertEquals(SwapReviewRecipientModel.Hidden, quote.reviewRecipient(wallet, registry))
        verifyNoMoreInteractions(registry, wallet)
    }

    private suspend fun prepareExternalQuote() {
        `when`(receiveChain.name).thenReturn("Bittensor")
        `when`(receiveChain.addressPrefix).thenReturn(42)
        `when`(receiveAsset.chainId).thenReturn("receive")
        `when`(registry.getChain("receive")).thenReturn(receiveChain)
        `when`(quote.assetOut).thenReturn(receiveAsset)
        `when`(quote.hasExternalStep).thenReturn(true)
    }
}
