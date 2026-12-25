package io.novafoundation.nova.feature_gift_impl.domain

import io.novafoundation.nova.common.validation.ValidationStatus
import io.novafoundation.nova.feature_account_api.domain.model.requireAccountIdKeyIn
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.usesEvmTransfers
import java.security.SecureRandom
import io.novafoundation.nova.common.address.AccountIdKey
import io.novafoundation.nova.common.address.intoKey
import io.novafoundation.nova.common.data.secrets.v2.keypair
import io.novafoundation.nova.common.data.secrets.v2.publicKey
import io.novafoundation.nova.common.utils.isZero
import io.novafoundation.nova.common.utils.onFailureInstance
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentCurrency.Asset.Companion.toFeePaymentCurrency
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_gift_impl.data.GiftSecretsRepository
import io.novafoundation.nova.feature_gift_impl.data.GiftsRepository
import io.novafoundation.nova.feature_gift_impl.domain.models.CreateGiftModel
import io.novafoundation.nova.feature_gift_impl.domain.models.Gift
import io.novafoundation.nova.feature_gift_impl.domain.models.GiftFee
import io.novafoundation.nova.feature_gift_impl.domain.models.coversGiftFunding
import io.novafoundation.nova.feature_gift_impl.domain.models.withGiftClaimBuffer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.existentialDeposit
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransfersValidationSystem
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.BaseAssetTransfer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.amountInPlanks
import io.novafoundation.nova.feature_wallet_api.domain.SendUseCase
import io.novafoundation.nova.feature_wallet_api.domain.TransferPurpose
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.TransactionExecution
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.BigInteger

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
    ): Result<GiftSubmission<GiftId>>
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
        val evm = model.chainAsset.usesEvmTransfers()
        val fundingRecipient = if (evm) SecureRandom().generateSeed(20).intoKey() else model.chain.emptyAccountIdKey()
        val claimGiftFee = getSubmissionFee(
            model = model,
            transferMax = true,
            giftAccountId = if (evm) model.senderMetaAccount.requireAccountIdKeyIn(model.chain) else model.chain.emptyAccountIdKey(),
            coroutineScope = coroutineScope
        ).withGiftClaimBuffer()
        val claimFeeAmount = model.chainAsset.amountFromPlanks(claimGiftFee.amount)

        val createGiftFee = getSubmissionFee(
            model = model.copy(amount = model.amount + claimFeeAmount),
            transferMax = transferAllToCreateGift,
            giftAccountId = fundingRecipient,
            coroutineScope = coroutineScope
        )
        GiftFee(
            createGiftFee = createGiftFee,
            claimGiftFee = claimGiftFee,
            fundingRecipient = model.chain.addressOf(fundingRecipient)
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
    ): Result<GiftSubmission<GiftId>> {
        return try {
            val giftAccountId = createAndStoreRandomGiftAccount(giftModel.chain.id)
            val giftTransfer = transfer.copy(recipient = giftModel.chain.addressOf(giftAccountId))
            if (fee is EvmFee) {
                fundEvmGift(giftModel, giftAccountId, giftTransfer, fee, coroutineScope)
            } else {
                sendUseCase.performOnChainTransferAndAwaitExecution(giftTransfer, fee, coroutineScope)
                    .map { GiftSubmission.Completed(saveGift(giftModel, giftAccountId, Gift.Status.PENDING)) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }

    private suspend fun fundEvmGift(
        giftModel: CreateGiftModel,
        accountId: AccountIdKey,
        transfer: WeightedAssetTransfer,
        fee: EvmFee,
        coroutineScope: CoroutineScope
    ): Result<GiftSubmission<GiftId>> {
        // Keep the original claim reserve separate from the nominal amount shown in the link.
        val expectedFundingAmount = transfer.amountInPlanks
        val giftId = runCatching {
            val transfers = getAssetTransfers(giftModel.chainAsset)
            val required = transfers.calculateFeeForSubmission(transfer, coroutineScope) as EvmFee
            val balance = getFundingBalance(giftModel)
            val status = transfer.validateGiftSubmission(required, balance)
            if (status is ValidationStatus.NotValid) {
                withContext(NonCancellable) { giftSecretsRepository.removeGiftAccountSeed(accountId.value) }
                return Result.success(GiftSubmission.ReviewRequired(status))
            }

            saveGift(giftModel, accountId, Gift.Status.AWAITING_FUNDING, expectedFundingAmount)
        }.onFailureInstance { failure: Exception ->
            removeUnusedSeed(accountId.value, failure)
        }.getOrThrow()
        val submission = sendUseCase.performOnChainTransferAndAwaitExecution(transfer, fee, coroutineScope, purpose = TransferPurpose.GIFT_FUNDING)

        val confirmed = submission.getOrNull() as? TransactionExecution.Ethereum
        if (confirmed != null) return confirmGiftFunding(giftId, confirmed.ethereumTransactionExecution.extrinsicHash)
        val failure = submission.exceptionOrNull() ?: error("Expected Ethereum funding receipt")
        return when (failure) {
            is EvmSubmissionException.Dropped, is EvmSubmissionException.Reverted -> {
                recoverGiftFunding(giftModel, accountId, giftId, expectedFundingAmount, failure)
            }
            // The transaction was handed to the network, so a node error does not prove that it can never fund the gift.
            is EvmSubmissionException.Pending, is EvmSubmissionException.Rejected -> Result.failure(failure)
            is CancellationException -> throw failure
            else -> discardUnfundedGift(accountId, giftId, failure)
        }
    }

    private suspend fun getFundingBalance(model: CreateGiftModel): BigInteger {
        val sender = model.senderMetaAccount.requireAccountIdKeyIn(model.chain)
        val balance = assetSourceRegistry.sourceFor(model.chainAsset).balance
        return balance.queryAccountBalance(model.chain, model.chainAsset, sender.value).transferable
    }

    private suspend fun recoverGiftFunding(
        giftModel: CreateGiftModel,
        accountId: AccountIdKey,
        giftId: GiftId,
        expectedFundingAmount: BigInteger,
        failure: EvmSubmissionException
    ): Result<GiftSubmission<GiftId>> {
        val balance = runCatching {
            val balanceSource = assetSourceRegistry.sourceFor(giftModel.chainAsset).balance
            balanceSource.queryAccountBalance(giftModel.chain, giftModel.chainAsset, accountId.value)
        }.getOrElse { error ->
            if (error is CancellationException || error !is Exception) throw error
            return Result.failure(EvmSubmissionException.Pending(failure.hash, error))
        }

        return when {
            balance.coversGiftFunding(expectedFundingAmount) -> confirmGiftFunding(giftId, failure.hash)
            // A reorg can still replace this receipt. Report the failure, but keep the draft and its seed.
            failure is EvmSubmissionException.Reverted && balance.total.isZero -> Result.failure(failure)
            else -> Result.failure(EvmSubmissionException.Pending(failure.hash, failure))
        }
    }

    private suspend fun confirmGiftFunding(giftId: GiftId, hash: String): Result<GiftSubmission<GiftId>> {
        return try {
            giftsRepository.updateGiftState(giftId, expected = Gift.Status.AWAITING_FUNDING, updated = Gift.Status.PENDING)
            Result.success(GiftSubmission.Completed(giftId))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // The transfer is already funded. Keep the draft and its seed for reconciliation.
            Result.failure(EvmSubmissionException.Pending(hash, failure))
        }
    }

    private suspend fun discardUnfundedGift(accountId: AccountIdKey, giftId: GiftId, failure: Throwable): Result<GiftSubmission<GiftId>> {
        if (giftsRepository.removeUnfundedGift(giftId)) {
            giftSecretsRepository.removeGiftAccountSeed(accountId.value)
        }

        return Result.failure(failure)
    }

    private suspend fun saveGift(
        model: CreateGiftModel,
        accountId: AccountIdKey,
        status: Gift.Status,
        expectedFundingAmount: BigInteger? = null
    ): GiftId {
        return giftsRepository.saveNewGift(
            accountIdKey = accountId,
            amount = model.chainAsset.planksFromAmount(model.amount),
            expectedFundingAmount = expectedFundingAmount,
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
        runCatching {
            giftSecretsRepository.putGiftAccountSeed(accountId, giftSeed)
        }.onFailureInstance { failure: Exception ->
            removeUnusedSeed(accountId, failure)
        }.getOrThrow()
        return accountId.intoKey()
    }

    private suspend fun removeUnusedSeed(accountId: ByteArray, failure: Exception) {
        withContext(NonCancellable) {
            try {
                giftSecretsRepository.removeGiftAccountSeed(accountId)
            } catch (cleanupFailure: Exception) {
                failure.addSuppressed(cleanupFailure)
            }
        }
    }
}
