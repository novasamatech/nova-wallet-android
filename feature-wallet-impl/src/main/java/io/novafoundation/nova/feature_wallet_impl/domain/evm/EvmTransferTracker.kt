package io.novafoundation.nova.feature_wallet_impl.domain.evm

import android.util.Log
import io.novafoundation.nova.common.di.scope.FeatureScope
import io.novafoundation.nova.common.utils.coroutines.RootScope
import io.novafoundation.nova.common.utils.sequrity.AutomaticInteractionGate
import io.novafoundation.nova.core_db.dao.OperationDao
import io.novafoundation.nova.core_db.model.operation.EvmTransferTrackingLocal
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal
import io.novafoundation.nova.core_db.model.operation.OperationLocal
import io.novafoundation.nova.core_db.model.operation.TransferOperationJoin
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransactionService
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.runtime.ext.hasHttpNodes
import io.novafoundation.nova.runtime.ext.isEnabled
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.math.BigInteger
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds

@FeatureScope
internal class EvmTransferTracker @Inject constructor(
    private val operations: OperationDao,
    private val chainRegistry: ChainRegistry,
    private val transactionService: EvmTransactionService,
    private val interactionGate: AutomaticInteractionGate,
    private val rootScope: RootScope,
    private val freshSubmissions: FreshEvmSubmissions,
) {

    fun start() {
        rootScope.launch(Dispatchers.Default) { run() }
    }

    internal suspend fun run() = coroutineScope {
        val windows = trackingWindows().stateIn(this, SharingStarted.Eagerly, Window(foreground = false))
        windows.map { it.foreground || it.backgroundKeys.isNotEmpty() }.distinctUntilChanged().collectLatest { active ->
            if (active) trackPendingTransfers(windows)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun trackingWindows(): Flow<Window> = interactionGate.isInteractionAllowedFlow
        .distinctUntilChanged()
        .dropWhile { allowed -> !allowed }
        .flatMapLatest { allowed ->
            if (allowed) {
                flowOf(Window(foreground = true))
            } else {
                freshSubmissions.backgroundKeys().map { keys -> Window(foreground = false, backgroundKeys = keys) }
            }
        }

    private suspend fun trackPendingTransfers(windows: Flow<Window>) = coroutineScope {
        val jobs = mutableMapOf<EvmTransferKey, Job>()
        var wasForeground = false

        combine(pendingTransfers(), windows) { candidates, window -> candidates to window }.collect { (candidates, window) ->
            val eligible = candidates.filter { candidate ->
                window.foreground || candidate.key in window.backgroundKeys
            }.associateBy(Candidate::key)

            for (key in jobs.keys - eligible.keys) {
                jobs.remove(key)?.cancelAndJoin()
            }
            if (window.foreground && !wasForeground) {
                // Recheck undecided, one-shot recovery reads when the wallet returns to the foreground.
                jobs.entries.removeAll { it.value.isCompleted }
            }
            wasForeground = window.foreground

            for ((key, candidate) in eligible) {
                jobs.getOrPut(key) { launch { followTransfer(candidate, windows) } }
            }
        }
    }

    private fun pendingTransfers(): Flow<List<Candidate>> {
        return combine(
            operations.observePendingEvmTransfers(),
            operations.observeLegacyPendingTransfers(),
            chainRegistry.chainsById
        ) { tracked, legacy, chains ->
            val migrated = legacy.mapNotNull { it.toCandidate(chains) }
            val submitted = tracked.mapNotNull { tracking ->
                val chain = chains[tracking.chainId]?.takeIf { it.isEthereumBased && it.isEnabled } ?: return@mapNotNull null
                Candidate(tracking, chain)
            }
            migrated + submitted
        }
    }

    private suspend fun followTransfer(candidate: Candidate, windows: Flow<Window>): Unit = coroutineScope {
        val tracking = candidate.tracking
        val connection = launch { keepSocketDuringBackgroundChecks(candidate, windows) }

        try {
            candidate.previous?.let { adoptPendingTransfer(it, tracking) }
            val outcome = transactionService.trackTransfer(
                candidate.chain,
                tracking.hash,
                tracking.sender,
                tracking.nonce,
                candidate.age,
                recheckStaleNonce = tracking.recipient != null && tracking.nonce != null
            )
            if (outcome != null) {
                writeOutcome(tracking, outcome)
                freshSubmissions.remove(candidate.key)
            }
        } catch (failure: Throwable) {
            if (failure is CancellationException || failure is Error) throw failure
            Log.w("EvmTransferTracker", "Could not track an EVM transfer")
        } finally {
            connection.cancel()
        }
    }

    private suspend fun keepSocketDuringBackgroundChecks(candidate: Candidate, windows: Flow<Window>) {
        val connection = chainRegistry.getConnectionOrNull(candidate.tracking.chainId) ?: return
        if (candidate.chain.nodes.hasHttpNodes()) return

        windows.map { candidate.key in it.backgroundKeys }.distinctUntilChanged().collectLatest { allowed ->
            if (allowed) connection.keepActiveInBackground()
        }
    }

    private suspend fun adoptPendingTransfer(previous: TransferOperationJoin, tracking: EvmTransferTrackingLocal) {
        val operation = OperationLocal.manualTransfer(
            hash = tracking.hash,
            address = previous.base.address,
            chainId = tracking.chainId,
            chainAssetId = previous.base.assetId.assetId,
            amount = previous.transfer.amount,
            senderAddress = tracking.sender,
            receiverAddress = previous.transfer.receiver,
            fee = previous.transfer.fee,
            status = OperationBaseLocal.Status.PENDING,
            source = OperationBaseLocal.Source.APP,
            operationId = "evm:${tracking.hash}",
            submittedAt = tracking.submittedAt
        )
        operations.adoptLegacyEvmTransfer(previous, operation, tracking)
    }

    private suspend fun writeOutcome(tracking: EvmTransferTrackingLocal, outcome: EvmTransferOutcome) {
        val included = outcome as? EvmTransferOutcome.Included
        val status = if (included?.successful == true) OperationBaseLocal.Status.COMPLETED else OperationBaseLocal.Status.FAILED
        val fee = if (outcome == EvmTransferOutcome.Dropped) BigInteger.ZERO else included?.fee

        operations.resolveEvmTransfer(tracking.chainId, tracking.hash, status, fee, included?.blockHash, included?.blockNumber)
    }

    private fun TransferOperationJoin.toCandidate(chains: Map<String, Chain>): Candidate? {
        val chain = chains[base.assetId.chainId] ?: return null
        val type = chain.assetsById[base.assetId.assetId]?.type
        if (!chain.isEnabled || !chain.isEthereumBased || (type != Chain.Asset.Type.EvmNative && type !is Chain.Asset.Type.EvmErc20)) return null

        val hash = base.hash?.lowercase() ?: return null
        val tracking = EvmTransferTrackingLocal(chain.id, hash, transfer.sender, nonce = null, submittedAt = base.time)
        return Candidate(tracking, chain, previous = this)
    }

    private class Candidate(val tracking: EvmTransferTrackingLocal, val chain: Chain, val previous: TransferOperationJoin? = null) {

        val key = EvmTransferKey(tracking.chainId, tracking.hash)

        val age get() = (System.currentTimeMillis() - tracking.submittedAt).coerceAtLeast(0).milliseconds
    }

    private data class Window(val foreground: Boolean, val backgroundKeys: Set<EvmTransferKey> = emptySet())
}
