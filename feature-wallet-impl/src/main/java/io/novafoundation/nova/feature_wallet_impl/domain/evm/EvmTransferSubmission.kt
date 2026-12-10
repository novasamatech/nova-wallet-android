package io.novafoundation.nova.feature_wallet_impl.domain.evm

import android.util.Log
import io.novafoundation.nova.common.di.scope.FeatureScope
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import io.novafoundation.nova.common.utils.LOG_TAG
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.evmExecutionWaitBudget
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.SignedEvmTransaction
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.WalletRepository
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@FeatureScope
class EvmTransferSubmission @Inject constructor(
    private val walletRepository: WalletRepository,
    private val freshSubmissions: FreshEvmSubmissions,
) {

    private val broadcasts = ConcurrentHashMap<EvmTransferKey, CompletableDeferred<Result<Unit>>>()

    suspend fun submit(signed: SignedEvmTransaction, transfer: WeightedAssetTransfer, recordHistory: Boolean): Result<ExtrinsicSubmission> {
        val submission = signed.submission
        currentCoroutineContext().ensureActive()

        // Signing is cancellable. From this point a disappearing screen must not separate the
        // durable hash/nonce reservation from the single, bounded broadcast attempt.
        val key = EvmTransferKey(transfer.originChain.id, submission.hash)
        return withContext(NonCancellable) {
            val result = CompletableDeferred<Result<Unit>>()
            val existing = broadcasts.putIfAbsent(key, result)
            if (existing != null) return@withContext existing.await().map { submission }

            try {
                val outcome = reserveAndBroadcast(key, signed, transfer, recordHistory)
                result.complete(outcome)
                outcome.map { submission }
            } catch (failure: Throwable) {
                result.completeExceptionally(failure)
                throw failure
            } finally {
                broadcasts.remove(key, result)
            }
        }
    }

    private suspend fun reserveAndBroadcast(
        key: EvmTransferKey,
        signed: SignedEvmTransaction,
        transfer: WeightedAssetTransfer,
        recordHistory: Boolean
    ): Result<Unit> {
        val reserved = try {
            walletRepository.reserveEvmTransfer(key.hash, transfer, requireNotNull(signed.submission.evmNonce), recordHistory)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return Result.failure(failure)
        }

        if (!reserved) return Result.success(Unit)
        freshSubmissions.register(key, transfer.originChain.evmExecutionWaitBudget)

        return try {
            signed.broadcast()
            freshSubmissions.broadcastFinished(key)
            Result.success(Unit)
        } catch (rejected: EvmSubmissionException.Rejected) {
            freshSubmissions.remove(key)
            try {
                walletRepository.discardRejectedEvmSubmission(key.chainId, key.hash)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w(LOG_TAG, "Could not discard a rejected EVM submission", failure)
            }
            Result.failure(rejected)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            freshSubmissions.broadcastFinished(key)
            Result.failure(EvmSubmissionException.Pending(key.hash, failure))
        }
    }

    suspend fun awaitInclusion(chain: Chain, hash: String): Result<EvmTransferOutcome.Included> {
        val outcome = try {
            withTimeoutOrNull(chain.evmExecutionWaitBudget) { walletRepository.awaitEvmSubmission(chain.id, hash) }
        } catch (pending: EvmSubmissionException.Pending) {
            return Result.failure(pending)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return Result.failure(EvmSubmissionException.Pending(hash, failure))
        }

        return when (outcome) {
            is EvmTransferOutcome.Included -> if (outcome.successful) Result.success(outcome) else Result.failure(EvmSubmissionException.Reverted(hash))
            EvmTransferOutcome.Dropped -> Result.failure(EvmSubmissionException.Dropped(hash))
            null -> Result.failure(EvmSubmissionException.Pending(hash))
        }
    }
}
