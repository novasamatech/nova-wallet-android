package io.novafoundation.nova.feature_wallet_impl.domain.evm

import io.novafoundation.nova.feature_wallet_api.domain.TransferPurpose
import io.novafoundation.nova.feature_wallet_impl.data.source.EvmTrackingSource
import io.novafoundation.nova.common.di.scope.FeatureScope
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.evmWatchTiming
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
    private val tracking: EvmTrackingSource,
    private val freshSubmissions: FreshEvmSubmissions,
) {

    private val broadcasts = ConcurrentHashMap<EvmTransferKey, CompletableDeferred<Result<Unit>>>()

    suspend fun submit(signed: SignedEvmTransaction, transfer: WeightedAssetTransfer, purpose: TransferPurpose): Result<ExtrinsicSubmission> {
        currentCoroutineContext().ensureActive()
        val key = EvmTransferKey(chainId = transfer.originChain.id, hash = signed.submission.hash)

        // Screen cancellation cannot interrupt the durable reservation or the bounded initial handoff.
        return withContext(NonCancellable) {
            singleBroadcast(key) { reserveAndBroadcast(key, signed, transfer, purpose) }.map { signed.submission }
        }
    }

    private suspend fun singleBroadcast(key: EvmTransferKey, action: suspend () -> Result<Unit>): Result<Unit> {
        val result = CompletableDeferred<Result<Unit>>()
        val existing = broadcasts.putIfAbsent(key, result)
        if (existing != null) return existing.await()

        try {
            val outcome = action()
            result.complete(outcome)
            return outcome
        } catch (failure: Throwable) {
            result.completeExceptionally(failure)
            throw failure
        } finally {
            broadcasts.remove(key, result)
        }
    }

    private suspend fun reserveAndBroadcast(
        key: EvmTransferKey,
        signed: SignedEvmTransaction,
        transfer: WeightedAssetTransfer,
        purpose: TransferPurpose
    ): Result<Unit> {
        val reserved = try {
            tracking.reserve(signed.submission, transfer, purpose)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return Result.failure(failure)
        }

        if (!reserved) return storedResult(key)
        freshSubmissions.register(key, transfer.originChain.evmWatchTiming.waitBudget)

        return try {
            signed.broadcast()
            Result.success(Unit)
        } catch (rejected: EvmSubmissionException.Rejected) {
            freshSubmissions.remove(key)
            try {
                if (!tracking.discardRejected(key.chainId, key.hash)) {
                    // A receipt or indexed transfer may have won the race with this RPC response.
                    return storedResult(key)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // The stored outcome is unknown. Keep the gift key until the tracker can reconcile it.
                return Result.failure(EvmSubmissionException.Pending(key.hash, failure))
            }
            Result.failure(rejected)
        } catch (pending: EvmSubmissionException.Pending) {
            Result.failure(pending)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(EvmSubmissionException.Pending(key.hash, failure))
        } finally {
            freshSubmissions.broadcastFinished(key)
        }
    }

    private suspend fun storedResult(key: EvmTransferKey): Result<Unit> {
        // A pending reservation may already be in the network. Never send the duplicate.
        val outcome = try {
            tracking.resolvedOutcome(key.chainId, key.hash)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return Result.failure(EvmSubmissionException.Pending(key.hash, failure))
        }

        return when (outcome) {
            is EvmTransferOutcome.Included -> if (outcome.successful) Result.success(Unit) else Result.failure(EvmSubmissionException.Reverted(key.hash))
            EvmTransferOutcome.Dropped -> Result.failure(EvmSubmissionException.Dropped(key.hash))
            null -> Result.failure(EvmSubmissionException.Pending(key.hash))
        }
    }

    suspend fun awaitInclusion(chain: Chain, hash: String): Result<EvmTransferOutcome.Included> {
        val outcome = try {
            withTimeoutOrNull(chain.evmWatchTiming.waitBudget) { walletRepository.awaitEvmSubmission(chain.id, hash) }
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
