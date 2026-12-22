package io.novafoundation.nova.feature_wallet_impl.domain.evm

import android.util.Log
import io.novafoundation.nova.common.utils.LOG_TAG
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmissionCallbacks
import io.novafoundation.nova.feature_wallet_api.domain.EvmSubmissionCallbacks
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

    suspend fun submit(
        signed: SignedEvmTransaction,
        transfer: WeightedAssetTransfer,
        purpose: TransferPurpose,
        submissionCallbacks: ExtrinsicSubmissionCallbacks? = null,
    ): Result<ExtrinsicSubmission> {
        currentCoroutineContext().ensureActive()
        val key = EvmTransferKey(chainId = transfer.originChain.id, hash = signed.submission.hash.lowercase())

        // Screen cancellation cannot interrupt the durable reservation or the bounded initial handoff.
        return withContext(NonCancellable) {
            singleBroadcast(
                key = key,
                allowJoining = submissionCallbacks == null,
            ) {
                reserveAndBroadcast(key, signed, transfer, purpose, submissionCallbacks)
            }.map { signed.submission }
        }
    }

    private suspend fun singleBroadcast(key: EvmTransferKey, allowJoining: Boolean, action: suspend () -> Result<Unit>): Result<Unit> {
        val result = CompletableDeferred<Result<Unit>>()
        val existing = broadcasts.putIfAbsent(key, result)
        // A second journal must never claim another caller's hash or skip its own pre-broadcast check.
        if (existing != null) return if (allowJoining) existing.await() else duplicateDeposit()

        return try {
            runCatching { action() }
                .onSuccess { result.complete(it) }
                .onFailure { result.completeExceptionally(it) }
                .getOrThrow()
        } finally {
            broadcasts.remove(key, result)
        }
    }

    private fun duplicateDeposit(): Result<Unit> {
        return Result.failure(IllegalStateException("The signed EVM deposit was already reserved"))
    }

    private suspend fun reserveAndBroadcast(
        key: EvmTransferKey,
        signed: SignedEvmTransaction,
        transfer: WeightedAssetTransfer,
        purpose: TransferPurpose,
        submissionCallbacks: ExtrinsicSubmissionCallbacks?,
    ): Result<Unit> {
        val reserved = runCatchingCancellable {
            tracking.reserve(signed.submission, transfer, purpose, submissionCallbacks)
        }.getOrElse { return Result.failure(it) }

        if (!reserved) return if (submissionCallbacks == null) storedResult(key) else duplicateDeposit()
        freshSubmissions.register(key, transfer.originChain.evmWatchTiming.waitBudget)

        val broadcast = try {
            runCatchingCancellable { signed.broadcast() }
        } finally {
            freshSubmissions.broadcastFinished(key)
        }

        return when (val failure = broadcast.exceptionOrNull()) {
            null, is EvmSubmissionException.Pending -> broadcast
            is EvmSubmissionException.Rejected -> handleRejection(key, signed.submission, submissionCallbacks, failure)
            else -> Result.failure(EvmSubmissionException.Pending(key.hash, failure))
        }
    }

    private suspend fun handleRejection(
        key: EvmTransferKey,
        submission: ExtrinsicSubmission.Evm,
        submissionCallbacks: ExtrinsicSubmissionCallbacks?,
        rejection: EvmSubmissionException.Rejected,
    ): Result<Unit> {
        val discarded = runCatchingCancellable {
            if (submissionCallbacks is EvmSubmissionCallbacks) {
                tracking.discardRejected(
                    chainId = key.chainId,
                    hash = key.hash,
                ) {
                    submissionCallbacks.onRejected(submission)
                }
            } else {
                tracking.discardRejected(key.chainId, key.hash)
            }
        }.getOrElse { failure ->
            Log.w(LOG_TAG, "Could not persist the EVM rejection (${failure.javaClass.simpleName})")
            return Result.failure(EvmSubmissionException.Pending(key.hash, failure))
        }

        // A receipt or indexed transfer may have won the race with this RPC response.
        if (!discarded) return storedResult(key)
        freshSubmissions.remove(key)
        return Result.failure(rejection)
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
