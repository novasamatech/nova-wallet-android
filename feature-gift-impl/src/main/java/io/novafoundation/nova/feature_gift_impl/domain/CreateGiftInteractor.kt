package io.novafoundation.nova.feature_gift_impl.domain

import io.novafoundation.nova.common.address.AccountIdKey
import io.novafoundation.nova.common.address.intoKey
import io.novafoundation.nova.common.data.secrets.v2.keypair
import io.novafoundation.nova.common.data.secrets.v2.publicKey
import io.novafoundation.nova.common.utils.isZero
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentCurrency.Asset.Companion.toFeePaymentCurrency
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_gift_impl.data.GiftSecretsRepository
import io.novafoundation.nova.feature_gift_impl.data.GiftsRepository
import io.novafoundation.nova.feature_gift_impl.domain.models.CreateGiftModel
import io.novafoundation.nova.feature_gift_impl.domain.models.Gift
import io.novafoundation.nova.feature_gift_impl.domain.models.GiftFee
import io.novafoundation.nova.feature_gift_impl.domain.models.withGiftClaimBuffer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.existentialDeposit
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransfersValidationSystem
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.BaseAssetTransfer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.domain.SendUseCase
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.feature_wallet_api.domain.model.planksFromAmount
import io.novafoundation.nova.runtime.ext.accountIdOf
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.ext.emptyAccountIdKey
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigDecimal

typealias GiftId = Long

interface CreateGiftInteractor {
    fun validationSystemFor(chainAsset: Chain.Asset, coroutineScope: CoroutineScope): AssetTransfersValidationSystem

    suspend fun getFee(
        model: CreateGiftModel,
        transferAllToCreateGift: Boolean,
        coroutineScope: CoroutineScope
    ): GiftFee

    suspend fun getExistentialDeposit(chainAsset: Chain.Asset): BigDecimal

    suspend fun createAndSaveGift(
        giftModel: CreateGiftModel,
        transfer: WeightedAssetTransfer,
        fee: SubmissionFee,
        coroutineScope: CoroutineScope
    ): Result<GiftId>
}

class RealCreateGiftInteractor(
    private val assetSourceRegistry: AssetSourceRegistry,
    private val chainRegistry: ChainRegistry,
    private val giftSecretsRepository: GiftSecretsRepository,
    private val giftsRepository: GiftsRepository,
    private val sendUseCase: SendUseCase,
    private val giftSecretsUseCase: GiftSecretsUseCase
) : CreateGiftInteractor {

    override fun validationSystemFor(chainAsset: Chain.Asset, coroutineScope: CoroutineScope): AssetTransfersValidationSystem {
        return getAssetTransfers(chainAsset)
            .getValidationSystem(coroutineScope)
    }

    override suspend fun getFee(
        model: CreateGiftModel,
        transferAllToCreateGift: Boolean,
        coroutineScope: CoroutineScope
    ): GiftFee = withContext(Dispatchers.Default) {
        val claimGiftFee = getSubmissionFee(
            model = model,
            transferMax = true,
            giftAccountId = model.chain.emptyAccountIdKey(),
            coroutineScope = coroutineScope
        ).withGiftClaimBuffer()
        val claimFeeAmount = model.chainAsset.amountFromPlanks(claimGiftFee.amount)

        val createGiftFee = getSubmissionFee(
            model = model.copy(amount = model.amount + claimFeeAmount),
            transferMax = transferAllToCreateGift,
            giftAccountId = model.chain.emptyAccountIdKey(),
            coroutineScope = coroutineScope
        )
        GiftFee(
            createGiftFee = createGiftFee,
            claimGiftFee = claimGiftFee
        )
    }

    override suspend fun getExistentialDeposit(chainAsset: Chain.Asset): BigDecimal {
        return assetSourceRegistry.existentialDeposit(chainAsset)
    }

    override suspend fun createAndSaveGift(
        giftModel: CreateGiftModel,
        transfer: WeightedAssetTransfer,
        fee: SubmissionFee,
        coroutineScope: CoroutineScope
    ): Result<GiftId> {
        val giftAccountId = runCatching { createAndStoreRandomGiftAccount(giftModel.chain.id) }
            .getOrElse { failure ->
                if (failure is CancellationException || failure is Error) throw failure
                return Result.failure(failure)
            }
        val address = giftModel.chain.addressOf(giftAccountId)
        val giftTransfer = transfer.copy(recipient = address)

        return if (fee is EvmFee) {
            fundEvmGift(giftModel, giftAccountId, giftTransfer, fee, coroutineScope)
        } else {
            sendUseCase.performOnChainTransferAndAwaitExecution(giftTransfer, fee, coroutineScope)
                .map { saveGift(giftModel, giftAccountId, Gift.Status.PENDING) }
        }
    }

    private suspend fun fundEvmGift(
        giftModel: CreateGiftModel,
        accountId: AccountIdKey,
        transfer: WeightedAssetTransfer,
        fee: EvmFee,
        coroutineScope: CoroutineScope
    ): Result<GiftId> {
        val giftId = saveGift(giftModel, accountId, Gift.Status.AWAITING_FUNDING)
        val submission = sendUseCase.performOnChainTransferAndAwaitExecution(transfer, fee, coroutineScope, recordEvmHistory = true)

        val failure = submission.exceptionOrNull() ?: return confirmGiftFunding(giftId)
        return when (failure) {
            is EvmSubmissionException.Dropped -> recoverDroppedGift(giftModel, accountId, giftId, failure)
            is EvmSubmissionException.Pending -> Result.failure(failure)
            is CancellationException -> throw failure
            else -> discardUnfundedGift(accountId, giftId, failure)
        }
    }

    private suspend fun recoverDroppedGift(
        giftModel: CreateGiftModel,
        accountId: AccountIdKey,
        giftId: GiftId,
        dropped: EvmSubmissionException.Dropped
    ): Result<GiftId> {
        val balanceSource = assetSourceRegistry.sourceFor(giftModel.chainAsset).balance
        val balance = runCatching { balanceSource.queryAccountBalance(giftModel.chain, giftModel.chainAsset, accountId.value) }
            .getOrElse { failure ->
                if (failure is CancellationException || failure is Error) throw failure
                return Result.failure(EvmSubmissionException.Pending(dropped.hash, failure))
            }

        return if (balance.total.isZero) {
            discardUnfundedGift(accountId, giftId, dropped)
        } else {
            confirmGiftFunding(giftId)
        }
    }

    private suspend fun confirmGiftFunding(giftId: GiftId): Result<GiftId> {
        giftsRepository.updateGiftState(giftId, expected = Gift.Status.AWAITING_FUNDING, updated = Gift.Status.PENDING)
        return Result.success(giftId)
    }

    private suspend fun discardUnfundedGift(accountId: AccountIdKey, giftId: GiftId, failure: Throwable): Result<GiftId> {
        if (giftsRepository.removeUnfundedGift(giftId)) {
            giftSecretsRepository.removeGiftAccountSeed(accountId.value)
        }

        return Result.failure(failure)
    }

    private suspend fun saveGift(model: CreateGiftModel, accountId: AccountIdKey, status: Gift.Status): GiftId {
        return giftsRepository.saveNewGift(
            accountIdKey = accountId,
            amount = model.chainAsset.planksFromAmount(model.amount),
            creatorMetaId = model.senderMetaAccount.id,
            fullChainAssetId = model.chainAsset.fullId,
            status = status
        )
    }

    private suspend fun getSubmissionFee(
        model: CreateGiftModel,
        transferMax: Boolean,
        giftAccountId: AccountIdKey,
        coroutineScope: CoroutineScope
    ): SubmissionFee {
        return withContext(Dispatchers.Default) {
            val transfer = model.mapToAssetTransfer(giftAccountId, transferMax)
            getAssetTransfers(model.chainAsset).calculateFee(transfer, coroutineScope = coroutineScope)
        }
    }

    private fun getAssetTransfers(chainAsset: Chain.Asset) = assetSourceRegistry.sourceFor(chainAsset).transfers

    private fun CreateGiftModel.mapToAssetTransfer(giftAccountId: AccountIdKey, transferMax: Boolean) = BaseAssetTransfer(
        sender = senderMetaAccount,
        recipient = chain.addressOf(giftAccountId),
        originChain = chain,
        originChainAsset = chainAsset,
        destinationChain = chain,
        destinationChainAsset = chainAsset,
        feePaymentCurrency = chainAsset.toFeePaymentCurrency(),
        amount = amount,
        transferringMaxAmount = transferMax
    )

    private suspend fun createAndStoreRandomGiftAccount(chainId: String): AccountIdKey {
        val chain = chainRegistry.getChain(chainId)
        val giftSeed = giftSecretsUseCase.createRandomGiftSeed()
        val giftSecrets = giftSecretsUseCase.createGiftSecrets(chain, giftSeed)

        val accountId = chain.accountIdOf(giftSecrets.keypair.publicKey)
        giftSecretsRepository.putGiftAccountSeed(accountId, giftSeed)

        return accountId.intoKey()
    }
}
