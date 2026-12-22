package io.novafoundation.nova.feature_gift_impl.domain

import io.novafoundation.nova.runtime.ethereum.EvmRpcException
import java.net.SocketTimeoutException
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.usesEvmTransfers
import kotlin.time.Duration
import kotlinx.coroutines.flow.collectLatest
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.evmWatchTiming
import io.novafoundation.nova.common.utils.flowOfAll
import io.novafoundation.nova.common.utils.isZero
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.addressIn
import io.novafoundation.nova.feature_gift_impl.data.GiftSecretsRepository
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.WalletRepository
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_gift_impl.data.GiftsRepository
import io.novafoundation.nova.feature_gift_impl.domain.models.Gift
import io.novafoundation.nova.feature_gift_impl.domain.models.coversGiftFunding
import io.novafoundation.nova.feature_gift_impl.domain.models.isClaimed
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.balances.model.ChainAssetBalance
import kotlinx.coroutines.CancellationException
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.runtime.multiNetwork.chainWithAsset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import io.novasama.substrate_sdk_android.hash.isPositive
import kotlinx.coroutines.flow.first

interface GiftsInteractor {
    fun observeGifts(fullChainAssetId: FullChainAssetId?): Flow<List<Gift>>

    suspend fun syncGiftsState()
}

private const val BALANCE_RECHECKS = 3

class RealGiftsInteractor(
    private val isGiftSpentUseCase: IsGiftSpentUseCase,
    private val giftsRepository: GiftsRepository,
    private val assetSourceRegistry: AssetSourceRegistry,
    private val chainRegistry: ChainRegistry,
    private val selectedAccountUseCase: SelectedAccountUseCase,
    private val walletRepository: WalletRepository,
    private val giftSecrets: GiftSecretsRepository,
    private val accounts: AccountRepository
) : GiftsInteractor {

    override fun observeGifts(fullChainAssetId: FullChainAssetId?): Flow<List<Gift>> = flowOfAll {
        val selectedMetaAccount = selectedAccountUseCase.getSelectedMetaAccount()

        giftsRepository.observeGifts()
            .map { gifts ->
                gifts.filter { it.creatorMetaId == selectedMetaAccount.id && it.status != Gift.Status.AWAITING_FUNDING }
                    .filter { it.filterByAsset(fullChainAssetId) }
                    .sortedByDescending { it.creationDate.time }
                    .sortedBy { it.status.isClaimed() }
            }
    }

    private fun Gift.filterByAsset(fullChainAssetId: FullChainAssetId?): Boolean {
        if (fullChainAssetId == null) return true

        return chainId == fullChainAssetId.chainId && assetId == fullChainAssetId.assetId
    }

    override suspend fun syncGiftsState(): Unit = coroutineScope {
        val active = mutableMapOf<Long, GiftWatch>()
        giftsRepository.observeGifts().collect { gifts ->
            val pending = gifts.filter { !it.status.isClaimed() }.associateBy { it.id }
            val obsolete = active.keys.filter { active.getValue(it).status != pending[it]?.status }
            for (id in obsolete) active.remove(id)?.job?.cancelAndJoin()
            for (gift in pending.values) {
                active.getOrPut(gift.id) {
                    GiftWatch(status = gift.status, job = launch { syncGift(gift) })
                }
            }
        }
    }

    private suspend fun syncGift(gift: Gift) {
        while (true) {
            try {
                watchGift(gift)
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the draft on RPC/DB failure and retry while this screen owns the watch.
                delay(30.seconds)
            }
        }
    }

    @Throws(SocketTimeoutException::class, EvmRpcException::class)
    private suspend fun watchGift(gift: Gift) {
        val (chain, asset) = chainRegistry.chainWithAsset(gift.chainId, gift.assetId)
        val address = chain.addressOf(gift.giftAccountId)
        when {
            gift.status == Gift.Status.AWAITING_FUNDING -> {
                walletRepository.observeGiftFunding(chain.id, address).collectLatest { funding ->
                    reconcileFunding(gift, chain, asset, funding)
                }
            }

            asset.usesEvmTransfers() -> {
                walletRepository.observeSuccessfulGiftSpend(chain.id, address).collectLatest { recipient ->
                    reconcileSpend(gift, chain, asset, recipient)
                }
            }

            else -> reconcileSpend(gift, chain, asset, recipient = null)
        }
    }

    private suspend fun reconcileFunding(gift: Gift, chain: Chain, asset: Chain.Asset, funding: EvmTransferOutcome?) {
        if (funding is EvmTransferOutcome.Included && funding.successful) {
            giftsRepository.updateGiftState(gift.id, Gift.Status.AWAITING_FUNDING, Gift.Status.PENDING)
            return
        }

        // Older drafts lack tracking data. A replacement may also have funded this address.
        val replacement = if (funding == EvmTransferOutcome.Dropped) ExpectedBalance.FUNDED else null
        val balance = queryBalance(gift, chain, asset, replacement)
        if (balance.coversGiftFunding(gift.expectedFundingAmount)) {
            giftsRepository.updateGiftState(gift.id, Gift.Status.AWAITING_FUNDING, Gift.Status.PENDING)
        } else if (funding is EvmTransferOutcome.Included && balance.total.isZero) {
            withContext(NonCancellable) {
                if (giftsRepository.removeUnfundedGift(gift.id)) giftSecrets.removeGiftAccountSeed(gift.giftAccountId)
            }
        }
    }

    @Throws(SocketTimeoutException::class, EvmRpcException::class)
    private suspend fun reconcileSpend(gift: Gift, chain: Chain, asset: Chain.Asset, recipient: String?) {
        val expected = if (recipient != null) ExpectedBalance.EMPTY else null
        val balance = queryBalance(gift, chain, asset, expected)
        if (!isGiftSpentUseCase.isSpent(chain, asset, gift.giftAccountId, balance.total, confirmedSpend = recipient != null)) return

        val confirmedRecipient = if (recipient == null && asset.usesEvmTransfers()) {
            val sender = chain.addressOf(gift.giftAccountId)
            if (walletRepository.pendingEvmSubmission(chain.id, sender) != null) return
            if (!walletRepository.confirmedEvmNonce(chain.id, sender).isPositive()) return
            // The receipt can have landed between the first Room emission and the balance check.
            walletRepository.observeSuccessfulGiftSpend(chain.id, sender).first()
        } else {
            recipient
        }

        val creator = confirmedRecipient?.let { accounts.getMetaAccount(gift.creatorMetaId).addressIn(chain) }
        val status = if (confirmedRecipient != null && confirmedRecipient.equals(creator, ignoreCase = true)) Gift.Status.RECLAIMED else Gift.Status.CLAIMED
        giftsRepository.updateGiftState(gift.id, Gift.Status.PENDING, status)
    }

    private enum class ExpectedBalance { EMPTY, FUNDED }

    private suspend fun queryBalance(gift: Gift, chain: Chain, asset: Chain.Asset, expected: ExpectedBalance?): ChainAssetBalance {
        val source = assetSourceRegistry.sourceFor(asset).balance
        // The receipt and the balance can come from different RPC nodes. Only recheck a conflicting read.
        var balance = source.queryAccountBalance(chain, asset, gift.giftAccountId)
        if (expected == null) return balance

        val interval = chain.evmWatchTiming.pollIntervalForAge(Duration.ZERO)
        repeat(BALANCE_RECHECKS) {
            val matches = when (expected) {
                ExpectedBalance.EMPTY -> balance.total.isZero
                ExpectedBalance.FUNDED -> balance.coversGiftFunding(gift.expectedFundingAmount)
            }
            if (matches) return balance
            delay(interval)
            balance = source.queryAccountBalance(chain, asset, gift.giftAccountId)
        }
        return balance
    }

    private class GiftWatch(val status: Gift.Status, val job: Job)
}
