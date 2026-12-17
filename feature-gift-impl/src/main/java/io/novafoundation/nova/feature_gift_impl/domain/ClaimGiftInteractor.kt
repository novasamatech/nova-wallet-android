package io.novafoundation.nova.feature_gift_impl.domain

import android.util.Log
import io.novafoundation.nova.common.utils.LOG_TAG
import io.novafoundation.nova.common.address.AccountIdKey
import io.novafoundation.nova.common.address.intoKey
import io.novafoundation.nova.common.data.secrets.v2.SecretStoreV2
import io.novafoundation.nova.common.data.secrets.v2.keypair
import io.novafoundation.nova.common.data.secrets.v2.publicKey
import io.novasama.substrate_sdk_android.hash.isPositive
import io.novafoundation.nova.common.utils.isZero
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentCurrency.Asset.Companion.toFeePaymentCurrency
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_account_api.data.model.decimalAmount
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.interfaces.CreateGiftMetaAccountUseCase
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.domain.model.isControllableWallet
import io.novafoundation.nova.feature_account_api.domain.model.requireAccountIdKeyIn
import io.novafoundation.nova.feature_gift_impl.domain.models.ClaimableGift
import io.novafoundation.nova.feature_gift_impl.domain.models.GiftAmountWithFee
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.BaseAssetTransfer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.asWeighted
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.WalletRepository
import io.novafoundation.nova.feature_wallet_api.domain.SendUseCase
import io.novafoundation.nova.feature_wallet_api.domain.model.PendingEvmSubmission
import io.novafoundation.nova.feature_wallet_api.domain.model.OriginFee
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.feature_wallet_api.domain.TransferPurpose
import io.novafoundation.nova.feature_gift_impl.domain.models.forGiftSpend
import io.novafoundation.nova.runtime.ext.accountIdOf
import io.novafoundation.nova.runtime.ext.accountIdOrNull
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.ext.emptyAccountId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novasama.substrate_sdk_android.runtime.AccountId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap

class GiftBalanceCannotCoverFee : Exception()

class GiftAlreadyClaimed : Exception()

class GiftClaimInProgress : Exception()

private data class GiftClaimAccount(val chainId: String, val accountId: AccountIdKey)

sealed interface PreparedGiftClaim {
    class Quoted(val amountWithFee: GiftAmountWithFee, val giftMetaAccount: MetaAccount) : PreparedGiftClaim

    class Pending(val submission: PendingEvmSubmission) : PreparedGiftClaim {

        fun matches(gift: ClaimableGift, recipient: MetaAccount): Boolean {
            val original = submission.recipient?.let(gift.chain::accountIdOrNull) ?: return false
            return original.contentEquals(recipient.accountIdIn(gift.chain))
        }
    }
}

interface ClaimGiftInteractor {

    suspend fun getClaimableGift(secret: ByteArray, chainId: String, assetId: Int): ClaimableGift

    suspend fun prepareClaim(gift: ClaimableGift, coroutineScope: CoroutineScope): PreparedGiftClaim

    suspend fun isGiftAlreadyClaimed(claimableGift: ClaimableGift): Boolean

    suspend fun claimGift(
        claimableGift: ClaimableGift,
        prepared: PreparedGiftClaim,
        giftRecipient: MetaAccount,
        coroutineScope: CoroutineScope
    ): Result<Unit>

    suspend fun getMetaAccount(metaId: Long): MetaAccount

    suspend fun getMetaAccountToClaimGift(): MetaAccount
}

class RealClaimGiftInteractor(
    private val giftSecretsUseCase: GiftSecretsUseCase,
    private val chainRegistry: ChainRegistry,
    private val assetSourceRegistry: AssetSourceRegistry,
    private val sendUseCase: SendUseCase,
    private val walletRepository: WalletRepository,
    private val createGiftMetaAccountUseCase: CreateGiftMetaAccountUseCase,
    private val secretStoreV2: SecretStoreV2,
    private val accountRepository: AccountRepository
) : ClaimGiftInteractor {

    private val activeClaims = ConcurrentHashMap.newKeySet<GiftClaimAccount>()

    override suspend fun getClaimableGift(secret: ByteArray, chainId: String, assetId: Int): ClaimableGift {
        val chain = chainRegistry.getChain(chainId)
        val giftSecrets = giftSecretsUseCase.createGiftSecrets(chain, secret)
        return ClaimableGift(
            accountId = chain.accountIdOf(giftSecrets.keypair.publicKey),
            chain = chain,
            chainAsset = chain.assetsById.getValue(assetId),
            secrets = giftSecrets
        )
    }

    override suspend fun prepareClaim(gift: ClaimableGift, coroutineScope: CoroutineScope): PreparedGiftClaim {
        pendingClaim(gift)?.let { return it }
        val giftWallet = createGiftMetaAccountUseCase.createTemporaryGiftMetaAccount(gift.chain, gift.secrets)
        return PreparedGiftClaim.Quoted(
            amountWithFee = getGiftAmountWithFee(gift, giftWallet, coroutineScope),
            giftMetaAccount = giftWallet
        )
    }

    private suspend fun pendingClaim(gift: ClaimableGift): PreparedGiftClaim.Pending? {
        if (!gift.chainAsset.usesEvmTransfers()) return null
        val submission = walletRepository.pendingEvmSubmission(gift.chain.id, gift.chain.addressOf(gift.accountId)) ?: return null
        return PreparedGiftClaim.Pending(submission)
    }

    override suspend fun isGiftAlreadyClaimed(claimableGift: ClaimableGift): Boolean {
        return pendingClaim(claimableGift) == null && isDrained(claimableGift)
    }

    private suspend fun isDrained(claimableGift: ClaimableGift): Boolean {
        if (!getGiftAccountBalance(claimableGift).isZero) return false
        if (!claimableGift.chainAsset.usesEvmTransfers()) return true

        val sender = claimableGift.chain.addressOf(claimableGift.accountId)
        return walletRepository.confirmedEvmNonce(claimableGift.chain.id, sender).isPositive()
    }

    private suspend fun getGiftAmountWithFee(
        claimableGift: ClaimableGift,
        giftMetaAccount: MetaAccount,
        coroutineScope: CoroutineScope
    ): GiftAmountWithFee {
        val accountBalance = claimableGift.chainAsset.amountFromPlanks(getGiftAccountBalance(claimableGift))
        val transferModel = createTransfer(
            claimableGift,
            giftMetaAccount,
            recipientAccountId = claimableGift.chain.emptyAccountId(),
            accountBalance
        )
        val calculatedFee = assetSourceRegistry.sourceFor(claimableGift.chainAsset)
            .transfers
            .calculateFee(transferModel, coroutineScope)

        val claimFee = calculatedFee.forGiftSpend(claimableGift.chainAsset)

        return GiftAmountWithFee(amount = accountBalance - claimFee.decimalAmount, fee = claimFee)
    }

    override suspend fun claimGift(
        claimableGift: ClaimableGift,
        prepared: PreparedGiftClaim,
        giftRecipient: MetaAccount,
        coroutineScope: CoroutineScope
    ): Result<Unit> {
        val account = GiftClaimAccount(chainId = claimableGift.chain.id, accountId = claimableGift.accountId.intoKey())
        if (!activeClaims.add(account)) return Result.failure(GiftClaimInProgress())

        return try {
            when (prepared) {
                is PreparedGiftClaim.Pending -> awaitPendingClaim(claimableGift, prepared, giftRecipient)
                is PreparedGiftClaim.Quoted -> {
                    // Another screen may have submitted while this quote was displayed.
                    pendingClaim(claimableGift)?.let { return awaitPendingClaim(claimableGift, it, giftRecipient) }
                    if (isDrained(claimableGift)) return Result.failure(GiftAlreadyClaimed())
                    if (prepared.amountWithFee.feeLeavesNoClaimableBalance) return Result.failure(GiftBalanceCannotCoverFee())

                    val recipient = giftRecipient.requireAccountIdKeyIn(claimableGift.chain)
                    submitClaim(claimableGift, prepared.amountWithFee, prepared.giftMetaAccount, recipient, coroutineScope)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        } finally {
            activeClaims.remove(account)
        }
    }

    private suspend fun awaitPendingClaim(gift: ClaimableGift, pending: PreparedGiftClaim.Pending, recipient: MetaAccount): Result<Unit> {
        val hash = pending.submission.hash
        if (!pending.matches(gift, recipient)) return Result.failure(EvmSubmissionException.Pending(hash))
        return sendUseCase.awaitEvmSubmission(gift.chain, hash)
    }

    private suspend fun submitClaim(
        claimableGift: ClaimableGift,
        giftAmountWithFee: GiftAmountWithFee,
        giftMetaAccount: MetaAccount,
        recipient: AccountIdKey,
        coroutineScope: CoroutineScope
    ): Result<Unit> {
        return try {
            secretStoreV2.putChainAccountSecrets(giftMetaAccount.id, claimableGift.accountId, claimableGift.secrets)
            val originFee = OriginFee(submissionFee = giftAmountWithFee.fee, deliveryFee = null)
            val giftTransfer = createTransfer(claimableGift, giftMetaAccount, recipient.value, giftAmountWithFee.amount).asWeighted(originFee)
            sendUseCase.performOnChainTransferAndAwaitExecution(giftTransfer, originFee.submissionFee, coroutineScope, purpose = TransferPurpose.GIFT_SPEND)
                .map {}
        } finally {
            withContext(NonCancellable) {
                try {
                    secretStoreV2.clearChainAccountsSecrets(giftMetaAccount.id, listOf(claimableGift.accountId))
                } catch (failure: Exception) {
                    // The receipt or unknown submission outcome is still authoritative.
                    Log.e(LOG_TAG, "Could not clear temporary gift signing secrets")
                }
            }
        }
    }

    override suspend fun getMetaAccount(metaId: Long): MetaAccount {
        return accountRepository.getMetaAccount(metaId)
    }

    override suspend fun getMetaAccountToClaimGift(): MetaAccount {
        val selectedMetaAccount = accountRepository.getSelectedMetaAccount()
        if (selectedMetaAccount.type.isControllableWallet()) return selectedMetaAccount

        val firstControllableWallet = accountRepository.getActiveMetaAccounts()
            .firstOrNull { it.type.isControllableWallet() }

        return firstControllableWallet ?: selectedMetaAccount
    }

    private suspend fun getGiftAccountBalance(claimableGift: ClaimableGift): BigInteger {
        val assetBalanceSource = assetSourceRegistry.sourceFor(claimableGift.chainAsset).balance

        return assetBalanceSource.queryAccountBalance(
            claimableGift.chain,
            claimableGift.chainAsset,
            claimableGift.accountId
        ).total
    }

    private fun createTransfer(
        giftModel: ClaimableGift,
        giftMetaAccount: MetaAccount,
        recipientAccountId: AccountId,
        amount: BigDecimal
    ): BaseAssetTransfer {
        return BaseAssetTransfer(
            sender = giftMetaAccount,
            recipient = giftModel.chain.addressOf(recipientAccountId),
            originChain = giftModel.chain,
            originChainAsset = giftModel.chainAsset,
            destinationChain = giftModel.chain,
            destinationChainAsset = giftModel.chainAsset,
            feePaymentCurrency = giftModel.chainAsset.toFeePaymentCurrency(),
            amount = amount,
            transferringMaxAmount = true
        )
    }
}

internal fun Chain.Asset.usesEvmTransfers(): Boolean = type == Chain.Asset.Type.EvmNative || type is Chain.Asset.Type.EvmErc20
