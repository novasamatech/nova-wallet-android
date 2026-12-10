package io.novafoundation.nova.feature_gift_impl.domain

import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_gift_impl.data.GiftsRepository
import io.novafoundation.nova.feature_gift_impl.domain.models.Gift
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSource
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.balances.AssetBalance
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.balances.model.ChainAssetBalance
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`
import java.math.BigInteger
import java.util.Date

class RecoverEvmGiftTest {

    private val gift = Gift(1, BigInteger.ONE, 2, "ethereum", 0, Gift.Status.AWAITING_FUNDING, ByteArray(20), Date(0))

    private val asset = mock(Chain.Asset::class.java)

    private val chain = mock(Chain::class.java).apply { `when`(assetsById).thenReturn(mapOf(gift.assetId to asset)) }

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val balances = mock(AssetBalance::class.java)

    private val source = mock(AssetSource::class.java).apply { `when`(balance).thenReturn(balances) }

    private val sources = mock(AssetSourceRegistry::class.java).apply { `when`(sourceFor(asset)).thenReturn(source) }

    private val repository = mock(GiftsRepository::class.java)

    private val selectedAccount = mock(SelectedAccountUseCase::class.java)

    private val interactor = RealGiftsInteractor(repository, sources, chainRegistry, selectedAccount)

    @Test
    fun `hides the gift in the list until funding is found`() = runBlocking {
        val wallet = mock(MetaAccount::class.java).apply { `when`(id).thenReturn(gift.creatorMetaId) }
        `when`(selectedAccount.getSelectedMetaAccount()).thenReturn(wallet)
        `when`(repository.observeGifts()).thenReturn(flowOf(listOf(gift)))

        assertTrue(interactor.observeGifts(fullChainAssetId = null).first().isEmpty())
    }

    @Test
    fun `restores a saved gift on the next sync when its balance appears`() = runBlocking {
        stubBalance(BigInteger.ONE)

        interactor.syncGiftsState()

        verify(repository).updateGiftState(gift.id, Gift.Status.AWAITING_FUNDING, Gift.Status.PENDING)
    }

    @Test
    fun `leaves an unfunded gift hidden instead of marking it claimed`() = runBlocking {
        stubBalance(BigInteger.ZERO)

        interactor.syncGiftsState()

        verify(balances).queryAccountBalance(chain, asset, gift.giftAccountId)
        verify(repository).getGifts()
        verifyNoMoreInteractions(repository)
    }

    private suspend fun stubBalance(balance: BigInteger) {
        `when`(repository.getGifts()).thenReturn(listOf(gift))
        `when`(chainRegistry.chainsById).thenReturn(MutableStateFlow(mapOf(gift.chainId to chain)))
        `when`(balances.queryAccountBalance(chain, asset, gift.giftAccountId))
            .thenReturn(ChainAssetBalance.fromFree(asset, balance))
    }
}
