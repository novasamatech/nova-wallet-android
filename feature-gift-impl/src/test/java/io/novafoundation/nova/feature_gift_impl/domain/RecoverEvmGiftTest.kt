package io.novafoundation.nova.feature_gift_impl.domain

import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransactionService
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.AssetHistory
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_gift_impl.data.GiftsRepository
import io.novafoundation.nova.feature_gift_impl.data.GiftSecretsRepository
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.WalletRepository
import io.novafoundation.nova.runtime.ext.ChainIds
import io.novafoundation.nova.runtime.ext.addressOf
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
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import java.math.BigInteger
import java.util.Date

class RecoverEvmGiftTest {

    private val gift = Gift(
        id = 1,
        amount = BigInteger.TEN,
        creatorMetaId = 2,
        chainId = "ethereum",
        assetId = 0,
        status = Gift.Status.AWAITING_FUNDING,
        giftAccountId = ByteArray(20),
        creationDate = Date(0),
        expectedFundingAmount = 12.toBigInteger()
    )

    private val asset = mock(Chain.Asset::class.java)

    private val evmTransactionService = mock(EvmTransactionService::class.java)

    private val chain = mock(Chain::class.java).apply {
        `when`(id).thenReturn(gift.chainId)
        `when`(isEthereumBased).thenReturn(true)
        `when`(assetsById).thenReturn(mapOf(gift.assetId to asset))
    }

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val balances = mock(AssetBalance::class.java)

    private val source = mock(AssetSource::class.java).apply { `when`(balance).thenReturn(balances) }

    private val sources = mock(AssetSourceRegistry::class.java).apply { `when`(sourceFor(asset)).thenReturn(source) }

    private val repository = mock(GiftsRepository::class.java)

    private val selectedAccount = mock(SelectedAccountUseCase::class.java)

    private val wallet = mock(WalletRepository::class.java)

    private val secrets = mock(GiftSecretsRepository::class.java)

    private val accounts = mock(AccountRepository::class.java)

    private val address = chain.addressOf(gift.giftAccountId)

    private val isGiftSpentUseCase = IsGiftSpentUseCase(
        evmTransactionService = evmTransactionService,
        walletRepository = wallet,
        assetSourceRegistry = sources
    )

    private val interactor = RealGiftsInteractor(
        isGiftSpentUseCase = isGiftSpentUseCase,
        giftsRepository = repository,
        assetSourceRegistry = sources,
        chainRegistry = chainRegistry,
        selectedAccountUseCase = selectedAccount,
        walletRepository = wallet,
        giftSecrets = secrets,
        accounts = accounts
    )

    @Test
    fun `hides the gift in the list until funding is found`() = runTest {
        val wallet = mock(MetaAccount::class.java).apply { `when`(id).thenReturn(gift.creatorMetaId) }
        `when`(selectedAccount.getSelectedMetaAccount()).thenReturn(wallet)
        `when`(repository.observeGifts()).thenReturn(flowOf(listOf(gift)))

        assertTrue(interactor.observeGifts(fullChainAssetId = null).first().isEmpty())
    }

    @Test
    fun `restores a saved gift on the next sync when its balance appears`() = runTest {
        stubBalance(gift.expectedFundingAmount)

        interactor.syncGiftsState()

        verify(repository).updateGiftState(gift.id, Gift.Status.AWAITING_FUNDING, Gift.Status.PENDING)
    }

    @Test
    fun `a partial balance without a tracking result cannot unlock a gift`() = runTest {
        stubBalance(BigInteger.ONE)

        interactor.syncGiftsState()

        verify(repository).observeGifts()
        verifyNoMoreInteractions(repository)
        verifyNoInteractions(secrets)
    }

    @Test
    fun `a partial replacement stays hidden without removing its seed after a revert`() = runTest {
        stubBalance(gift.amount - BigInteger.ONE)
        val reverted = EvmTransferOutcome.Included(successful = false, fee = null, blockHash = "0xabc", blockNumber = BigInteger.ONE)
        `when`(wallet.observeGiftFunding(gift.chainId, address)).thenReturn(flowOf(reverted))

        interactor.syncGiftsState()

        verify(repository).observeGifts()
        verifyNoMoreInteractions(repository)
        verifyNoInteractions(secrets)
    }

    @Test
    fun `leaves an unfunded gift hidden instead of marking it claimed`() = runTest {
        stubBalance(BigInteger.ZERO)

        interactor.syncGiftsState()

        verify(balances).queryAccountBalance(chain, asset, gift.giftAccountId)
        verify(repository).observeGifts()
        verifyNoMoreInteractions(repository)
    }

    @Test
    fun `an open list receives late funding without reopening or deleting the seed`() = runTest {
        stubBalance(BigInteger.ZERO)
        val included = EvmTransferOutcome.Included(successful = true, fee = null, blockHash = "0xabc", blockNumber = BigInteger.ONE)
        `when`(wallet.observeGiftFunding(gift.chainId, address)).thenReturn(flowOf(null, included))

        interactor.syncGiftsState()

        verify(repository).updateGiftState(gift.id, Gift.Status.AWAITING_FUNDING, Gift.Status.PENDING)
        verifyNoInteractions(secrets)
    }

    @Test
    fun `a late definitive failure removes only an unfunded draft and its seed`() = runTest {
        stubBalance(BigInteger.ZERO)
        val reverted = EvmTransferOutcome.Included(successful = false, fee = null, blockHash = "0xabc", blockNumber = BigInteger.ONE)
        `when`(wallet.observeGiftFunding(gift.chainId, address)).thenReturn(flowOf(reverted))
        `when`(repository.removeUnfundedGift(gift.id)).thenReturn(true)

        interactor.syncGiftsState()

        verify(secrets).removeGiftAccountSeed(gift.giftAccountId)
    }

    @Test
    fun `a dropped original with funded replacement stays shareable`() = runTest {
        stubBalance(gift.expectedFundingAmount + BigInteger.ONE)
        `when`(wallet.observeGiftFunding(gift.chainId, address)).thenReturn(flowOf(EvmTransferOutcome.Dropped))

        interactor.syncGiftsState()

        verify(repository).updateGiftState(gift.id, Gift.Status.AWAITING_FUNDING, Gift.Status.PENDING)
        verifyNoInteractions(secrets)
    }

    @Test
    fun `a replacement covering the nominal amount but missing the claim reserve stays hidden after restart`() = runTest {
        stubBalance(gift.expectedFundingAmount - BigInteger.ONE)
        `when`(wallet.observeGiftFunding(gift.chainId, address)).thenReturn(flowOf(EvmTransferOutcome.Dropped))

        interactor.syncGiftsState()

        verify(repository).observeGifts()
        verifyNoMoreInteractions(repository)
        verifyNoInteractions(secrets)
    }

    @Test
    fun `a successful sweep to the creator restores the reclaimed state after restart`() = runTest {
        val creatorAccount = ByteArray(20) { 0xab.toByte() }
        val creator = mock(MetaAccount::class.java)
        `when`(creator.accountIdIn(chain)).thenReturn(creatorAccount)
        `when`(accounts.getMetaAccount(gift.creatorMetaId)).thenReturn(creator)
        stubPendingSpend(BigInteger.ZERO, chain.addressOf(creatorAccount).lowercase())

        interactor.syncGiftsState()

        verify(repository).updateGiftState(gift.id, Gift.Status.PENDING, Gift.Status.RECLAIMED)
    }

    @Test
    fun `Base reclaim with confirmed payout and unspendable L1 refund is complete`() = runTest {
        val creatorId = ByteArray(20) { 2 }
        val creator = mock(MetaAccount::class.java)
        `when`(creator.accountIdIn(chain)).thenReturn(creatorId)
        `when`(accounts.getMetaAccount(gift.creatorMetaId)).thenReturn(creator)
        stubPendingSpend(22_000.toBigInteger(), chain.addressOf(creatorId))
        `when`(chain.id).thenReturn(ChainIds.BASE)
        val confirmed = flowOf(chain.addressOf(creatorId))
        `when`(wallet.observeSuccessfulGiftSpend(chain.id, address)).thenReturn(confirmed)
        val cost = mock(EvmFee::class.java)
        `when`(cost.displayAmount).thenReturn(25_000.toBigInteger())
        `when`(evmTransactionService.estimateNativeSweep(chain, gift.giftAccountId, 22_000.toBigInteger())).thenReturn(cost)

        interactor.syncGiftsState()

        verify(repository).updateGiftState(gift.id, Gift.Status.PENDING, Gift.Status.RECLAIMED)
    }

    @Test
    fun `Base gift spent on another device needs successful history and a balance below full transfer cost`() = runTest {
        stubPendingSpend(22_000.toBigInteger(), recipient = null)
        `when`(chain.id).thenReturn(ChainIds.BASE)
        `when`(wallet.observeSuccessfulGiftSpend(chain.id, address)).thenReturn(flowOf(null))
        `when`(wallet.confirmedEvmNonce(chain.id, address)).thenReturn(BigInteger.ONE)
        val history = mock(AssetHistory::class.java)
        `when`(source.history).thenReturn(history)
        `when`(history.hasSuccessfulOutgoingTransfer(chain, gift.giftAccountId)).thenReturn(true)
        val cost = mock(EvmFee::class.java)
        `when`(cost.displayAmount).thenReturn(25_000.toBigInteger())
        `when`(evmTransactionService.estimateNativeSweep(chain, gift.giftAccountId, 22_000.toBigInteger())).thenReturn(cost)

        interactor.syncGiftsState()

        verify(repository).updateGiftState(gift.id, Gift.Status.PENDING, Gift.Status.CLAIMED)
    }

    @Test
    fun `a successful payout with remaining funds keeps the gift accessible`() = runTest {
        stubPendingSpend(BigInteger.TEN, chain.addressOf(ByteArray(20) { 2 }))

        interactor.syncGiftsState()

        verify(repository).observeGifts()
        verifyNoMoreInteractions(repository)
        verifyNoInteractions(secrets)
    }

    @Test
    fun `unconfirmed replacement and zero balance preserve the draft and seed`() = runTest {
        stubBalance(BigInteger.ZERO)
        `when`(wallet.observeGiftFunding(gift.chainId, address)).thenReturn(flowOf(EvmTransferOutcome.Dropped))

        interactor.syncGiftsState()

        verify(repository).observeGifts()
        verifyNoMoreInteractions(repository)
        verifyNoInteractions(secrets)
    }

    @Test
    fun `a lagging balance on a newly funded gift cannot mark it claimed`() = runTest {
        stubPendingSpend(BigInteger.ZERO, recipient = null)
        `when`(wallet.confirmedEvmNonce(gift.chainId, address)).thenReturn(BigInteger.ZERO)

        interactor.syncGiftsState()

        verify(repository).observeGifts()
        verifyNoMoreInteractions(repository)
    }

    @Test
    fun `external claim needs both a drained gift and a confirmed spend`() = runTest {
        stubPendingSpend(BigInteger.ZERO, recipient = null)
        `when`(wallet.confirmedEvmNonce(gift.chainId, address)).thenReturn(BigInteger.ONE)

        interactor.syncGiftsState()

        verify(repository).updateGiftState(gift.id, Gift.Status.PENDING, Gift.Status.CLAIMED)
    }

    @Test
    fun `a lagging node catches up with a replacement without another Room emission`() = runTest {
        stubBalance(BigInteger.ZERO)
        `when`(wallet.observeGiftFunding(gift.chainId, address)).thenReturn(flowOf(EvmTransferOutcome.Dropped))
        `when`(balances.queryAccountBalance(chain, asset, gift.giftAccountId)).thenReturn(
            ChainAssetBalance.fromFree(asset, BigInteger.ZERO),
            ChainAssetBalance.fromFree(asset, gift.amount),
            ChainAssetBalance.fromFree(asset, gift.expectedFundingAmount)
        )

        interactor.syncGiftsState()

        verify(repository).updateGiftState(gift.id, Gift.Status.AWAITING_FUNDING, Gift.Status.PENDING)
        verifyNoInteractions(secrets)
    }

    @Test
    fun `an included reclaim waits for a lagging balance without a second receipt`() = runTest {
        val creatorAccount = ByteArray(20) { 0xab.toByte() }
        val creator = mock(MetaAccount::class.java)
        `when`(creator.accountIdIn(chain)).thenReturn(creatorAccount)
        `when`(accounts.getMetaAccount(gift.creatorMetaId)).thenReturn(creator)
        stubPendingSpend(BigInteger.TEN, chain.addressOf(creatorAccount))
        `when`(balances.queryAccountBalance(chain, asset, gift.giftAccountId)).thenReturn(
            ChainAssetBalance.fromFree(asset, BigInteger.TEN),
            ChainAssetBalance.fromFree(asset, BigInteger.ZERO)
        )

        interactor.syncGiftsState()

        verify(repository).updateGiftState(gift.id, Gift.Status.PENDING, Gift.Status.RECLAIMED)
    }

    private suspend fun stubPendingSpend(balance: BigInteger, recipient: String?) {
        stubBalance(balance)
        val issuedGift = Gift(
            id = gift.id,
            amount = gift.amount,
            creatorMetaId = gift.creatorMetaId,
            chainId = gift.chainId,
            assetId = gift.assetId,
            status = Gift.Status.PENDING,
            giftAccountId = gift.giftAccountId,
            creationDate = gift.creationDate
        )
        `when`(asset.type).thenReturn(Chain.Asset.Type.EvmNative)
        `when`(repository.observeGifts()).thenReturn(flowOf(listOf(issuedGift)))
        `when`(wallet.observeSuccessfulGiftSpend(gift.chainId, address)).thenReturn(flowOf(recipient))
    }

    private suspend fun stubBalance(balance: BigInteger) {
        `when`(repository.observeGifts()).thenReturn(flowOf(listOf(gift)))
        `when`(wallet.observeGiftFunding(gift.chainId, address)).thenReturn(flowOf(null))
        `when`(chainRegistry.chainsById).thenReturn(MutableStateFlow(mapOf(gift.chainId to chain)))
        `when`(balances.queryAccountBalance(chain, asset, gift.giftAccountId))
            .thenReturn(ChainAssetBalance.fromFree(asset, balance))
    }
}
