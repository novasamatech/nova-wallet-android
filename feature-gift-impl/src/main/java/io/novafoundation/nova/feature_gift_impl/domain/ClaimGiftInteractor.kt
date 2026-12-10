package io.novafoundation.nova.feature_gift_impl.domain

import io.novafoundation.nova.common.address.AccountIdKey
import io.novafoundation.nova.common.address.intoKey
import io.novafoundation.nova.common.data.secrets.v2.SecretStoreV2
import io.novafoundation.nova.common.data.secrets.v2.keypair
import io.novafoundation.nova.common.data.secrets.v2.publicKey
import io.novafoundation.nova.common.utils.isZero
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentCurrency.Asset.Companion.toFeePaymentCurrency
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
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
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.ext.accountIdOf
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.ext.emptyAccountId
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

interface ClaimGiftInteractor {

    suspend fun getClaimableGift(secret: ByteArray, chainId: String, assetId: Int): ClaimableGift

    suspend fun getGiftAmountWithFee(
        claimableGift: ClaimableGift,
        giftMetaAccount: MetaAccount,
        coroutineScope: CoroutineScope,
        reclaiming: Boolean = false
    ): GiftAmountWithFee

    suspend fun createTempMetaAccount(claimableGift: ClaimableGift): MetaAccount

    suspend fun isGiftAlreadyClaimed(claimableGift: ClaimableGift): Boolean

    suspend fun claimGift(
        claimableGift: ClaimableGift,
        giftAmountWithFee: GiftAmountWithFee,
        giftMetaAccount: MetaAccount,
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

    override suspend fun createTempMetaAccount(claimableGift: ClaimableGift): MetaAccount {
        return createGiftMetaAccountUseCase.createTemporaryGiftMetaAccount(claimableGift.chain, claimableGift.secrets)
    }

    override suspend fun isGiftAlreadyClaimed(claimableGift: ClaimableGift): Boolean {
        val giftBalance = getGiftAccountBalance(claimableGift)
        return giftBalance.isZero
    }

    override suspend fun getGiftAmountWithFee(
        claimableGift: ClaimableGift,
        giftMetaAccount: MetaAccount,
        coroutineScope: CoroutineScope,
        reclaiming: Boolean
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

        val claimFee = if (reclaiming && calculatedFee is EvmFee) {
            calculatedFee.copy(gasPricing = GasPricing.Legacy(calculatedFee.gasPricing.expectedFeePerGas))
        } else {
            calculatedFee
        }

        return GiftAmountWithFee(accountBalance - claimFee.decimalAmount, claimFee)
    }

    override suspend fun claimGift(
        claimableGift: ClaimableGift,
        giftAmountWithFee: GiftAmountWithFee,
        giftMetaAccount: MetaAccount,
        giftRecipient: MetaAccount,
        coroutineScope: CoroutineScope
    ): Result<Unit> {
        val account = GiftClaimAccount(claimableGift.chain.id, claimableGift.accountId.intoKey())
        if (!activeClaims.add(account)) return Result.failure(GiftClaimInProgress())

        return try {
            val recipient = giftRecipient.requireAccountIdKeyIn(claimableGift.chain)
            if (giftAmountWithFee.fee is EvmFee) {
                val sender = claimableGift.chain.addressOf(claimableGift.accountId)
                val pending = walletRepository.pendingEvmSubmission(claimableGift.chain.id, sender)
                if (pending != null) return resumeClaim(claimableGift, pending, recipient)
            }

            if (isGiftAlreadyClaimed(claimableGift)) return Result.failure(GiftAlreadyClaimed())
            if (giftAmountWithFee.feeLeavesNoClaimableBalance) return Result.failure(GiftBalanceCannotCoverFee())

            submitClaim(claimableGift, giftAmountWithFee, giftMetaAccount, recipient, coroutineScope)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        } finally {
            activeClaims.remove(account)
        }
    }

    private suspend fun resumeClaim(gift: ClaimableGift, pending: PendingEvmSubmission, recipient: AccountIdKey): Result<Unit> {
        sendUseCase.awaitEvmSubmission(gift.chain, pending.hash).getOrThrow()
        val submittedRecipient = pending.recipient?.let { gift.chain.accountIdOf(it).intoKey() }
        return if (submittedRecipient == recipient) Result.success(Unit) else Result.failure(GiftAlreadyClaimed())
    }

    private suspend fun submitClaim(
        claimableGift: ClaimableGift,
        giftAmountWithFee: GiftAmountWithFee,
        giftMetaAccount: MetaAccount,
        recipient: AccountIdKey,
        coroutineScope: CoroutineScope
    ): Result<Unit> {
        // Put secrets for temporary meta account in storage but for this operation only since signer logic requires secrets in secret storage
        secretStoreV2.putChainAccountSecrets(giftMetaAccount.id, claimableGift.accountId, claimableGift.secrets)

        return try {
            val originFee = OriginFee(submissionFee = giftAmountWithFee.fee, deliveryFee = null)
            val giftTransfer = createTransfer(claimableGift, giftMetaAccount, recipient.value, giftAmountWithFee.amount).asWeighted(originFee)
            sendUseCase.performOnChainTransferAndAwaitExecution(giftTransfer, originFee.submissionFee, coroutineScope, recordEvmHistory = false)
                .getOrThrow()
            Result.success(Unit)
        } finally {
            withContext(NonCancellable) {
                secretStoreV2.clearChainAccountsSecrets(giftMetaAccount.id, listOf(claimableGift.accountId))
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
