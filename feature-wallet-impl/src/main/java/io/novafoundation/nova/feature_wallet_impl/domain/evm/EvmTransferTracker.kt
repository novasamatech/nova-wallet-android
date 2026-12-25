package io.novafoundation.nova.feature_wallet_impl.domain.evm

import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.feature_wallet_impl.data.source.TrackedEvmTransfer
import io.novafoundation.nova.feature_wallet_impl.data.source.EvmTrackingSource
import android.util.Log
import io.novafoundation.nova.common.di.scope.FeatureScope
import io.novafoundation.nova.common.utils.coroutines.RootScope
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.common.utils.sequrity.AutomaticInteractionGate
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransactionService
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
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds

// The first broadcast and its receipt normally take less.
private val REBROADCAST_AGE = 1.minutes

@FeatureScope
internal class EvmTransferTracker @Inject constructor(
    private val trackingSource: EvmTrackingSource,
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
        launch { trackingSource.adoptLegacyTransfers() }
        val jobs = mutableMapOf<EvmTransferKey, Job>()
        var wasForeground = false

        combine(
            pendingTransfers(),
            windows
        ) { candidates, window -> candidates to window }.collect { (candidates, window) ->
            val eligible = candidates.filter { candidate ->
                window.foreground || candidate.key in window.backgroundKeys
            }.associateBy(Candidate::key)

            for (key in jobs.keys - eligible.keys) {
                jobs.remove(key)?.cancelAndJoin()
            }
            if (window.foreground && !wasForeground) {
                // Recheck unresolved transfers when the wallet returns to the foreground.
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
            trackingSource.pendingTransfers(),
            chainRegistry.chainsById
        ) { tracked, chains ->
            tracked.mapNotNull { tracking ->
                val chain = chains[tracking.chainId]?.takeIf { it.isEthereumBased && it.isEnabled } ?: return@mapNotNull null
                Candidate(tracking = tracking, chain = chain)
            }
        }
    }

    private suspend fun followTransfer(candidate: Candidate, windows: Flow<Window>): Unit = coroutineScope {
        val tracking = candidate.tracking
        val connection = launch { keepSocketDuringBackgroundChecks(candidate, windows) }
        val rebroadcast = launch { rebroadcastLostTransfer(candidate) }

        try {
            val outcome = transactionService.trackTransfer(
                chain = candidate.chain,
                hash = tracking.hash,
                senderAddress = tracking.sender,
                nonce = tracking.nonce,
                age = candidate.age,
                recheckStaleNonce = tracking.recheckStaleNonce
            )
            if (outcome != null) {
                persistOutcome(tracking, outcome)
                freshSubmissions.remove(candidate.key)
            }
        } catch (failure: Throwable) {
            if (failure is CancellationException || failure is Error) throw failure
            Log.w("EvmTransferTracker", "Could not track an EVM transfer")
        } finally {
            connection.cancel()
            rebroadcast.cancel()
        }
    }

    private suspend fun rebroadcastLostTransfer(candidate: Candidate) {
        val tracking = candidate.tracking
        val signedBytes = tracking.signedBytes ?: return
        delay(REBROADCAST_AGE - candidate.age)
        runCatchingCancellable { transactionService.rebroadcast(tracking.chainId, signedBytes, tracking.hash) }
            // Only a receipt or a used nonce settles the transfer. A node can also reject bytes that are already included.
            .onFailure { Log.w("EvmTransferTracker", "Could not rebroadcast an EVM transfer (${it.javaClass.simpleName})") }
    }

    private suspend fun persistOutcome(tracking: TrackedEvmTransfer, outcome: EvmTransferOutcome) {
        // A transient storage failure must not cause a second network submission or lose the receipt.
        try {
            trackingSource.resolve(tracking, outcome)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w("EvmTransferTracker", "Retrying EVM receipt persistence", failure)
            delay(1.seconds)
            trackingSource.resolve(tracking, outcome)
        }
    }

    private suspend fun keepSocketDuringBackgroundChecks(candidate: Candidate, windows: Flow<Window>) {
        val connection = chainRegistry.getConnectionOrNull(candidate.tracking.chainId) ?: return
        if (candidate.chain.nodes.hasHttpNodes()) return

        windows.map { candidate.key in it.backgroundKeys }.distinctUntilChanged().collectLatest { allowed ->
            if (allowed) connection.keepActiveInBackground()
        }
    }

    private class Candidate(val tracking: TrackedEvmTransfer, val chain: Chain) {

        val key = EvmTransferKey(chainId = tracking.chainId, hash = tracking.hash)

        val age get() = (System.currentTimeMillis() - tracking.submittedAt).coerceAtLeast(0).milliseconds
    }

    private data class Window(val foreground: Boolean, val backgroundKeys: Set<EvmTransferKey> = emptySet())
}
