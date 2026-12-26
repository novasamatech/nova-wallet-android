package io.novafoundation.nova.feature_swap_impl.domain.history

import android.util.Log
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.feature_swap_impl.data.repository.SwapHistoryRepository
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecutionTracker
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SwapHistoryInteractor @Inject constructor(
    private val historyRepository: SwapHistoryRepository,
    private val executionTracker: ExternalSwapExecutionTracker,
    private val recoveryInteractor: SwapOnChainRecoveryInteractor,
) {

    fun hasActiveSwapFlow(metaAccountId: Long): Flow<Boolean> = historyRepository.observeHasActiveSwap(metaAccountId)

    fun markHistoryViewed(metaAccountId: Long, records: List<SwapHistoryRecord>) {
        val active = records.filter { it.id.metaAccountId == metaAccountId && it.isActive }
        historyRepository.markHistoryViewed(metaAccountId, active.mapTo(mutableSetOf()) { it.id.swapId })
    }

    suspend fun trackActiveSwaps(metaAccountId: Long) {
        historyRepository.observeActiveExchanges(metaAccountId)
            .trackOnChain { records -> records.recoveryIds() }
            .collect()
    }

    fun observeHistory(metaAccountId: Long): Flow<List<SwapHistoryRecord>> =
        executionTracker.trackWhileVisible(historyRepository.observeHistory(metaAccountId)) { snapshot ->
            snapshot.orderKeys
        }
            .map { it.records }
            .trackOnChain { records -> records.recoveryIds() }

    fun observeHistoryDetails(metaAccountId: Long, swapId: String): Flow<SwapHistoryRecord?> = channelFlow {
        // One lookup per detail visit, independent of Room invalidations and foreground polling.
        var requestedResult = false
        observeDetails(metaAccountId, swapId).collect { record ->
            send(record)
            if (requestedResult || record?.externalExecution?.hasIncompleteResult != true) return@collect

            val key = record.latestOrderAttempt?.key ?: return@collect
            requestedResult = true
            launch { executionTracker.refreshMissingResult(key) }
        }
    }

    fun observeDetails(metaAccountId: Long, swapId: String): Flow<SwapHistoryRecord?> =
        executionTracker.trackWhileVisible(historyRepository.observeDetails(metaAccountId, swapId)) { record ->
            record?.createdOrderKeys().orEmpty()
        }
            .trackOnChain { record -> listOfNotNull(record?.takeIf { it.needsRecovery() }?.id) }
            .combine(executionTracker.unavailableOrders) { record, unavailable ->
                val key = record?.latestOrderAttempt?.key
                if (key in unavailable && record?.externalExecution?.isFinished == false) {
                    record.copy(isTrackingUnavailable = true)
                } else {
                    record
                }
            }
            .distinctUntilChanged()
            .transformLatest { record ->
                emit(record)
                if (record != null) refreshPaidFees(record)
            }

    private suspend fun refreshPaidFees(record: SwapHistoryRecord) {
        val positions = record.steps.indices.filter { index ->
            val step = record.steps[index]
            step.networkFees.any { it.isEstimated } && step.canResolveFees(record)
        }
        if (positions.isEmpty()) return

        runCatchingCancellable { historyRepository.refreshPaidFees(record, positions) }
            .onFailure { Log.w("SwapHistory", "Could not refresh paid fees", it) }
    }

    private fun SwapHistoryStep.canResolveFees(record: SwapHistoryRecord): Boolean = when (this) {
        is SwapHistoryStep.OnChain -> {
            val finished = status == SwapHistoryRecord.Status.COMPLETED || status == SwapHistoryRecord.Status.FAILED
            finished && execution?.signedHash != null
        }
        is SwapHistoryStep.ExchangerA -> {
            val order = record.externalExecution
            order?.signedHash != null && !order.isSimulated && (order.hasProviderDeposit || order.isFinished)
        }
    }

    private fun List<SwapHistoryRecord>.recoveryIds(): List<SwapHistoryItemId> = filter { it.needsRecovery() }.map { it.id }

    private fun SwapHistoryRecord.needsRecovery(): Boolean {
        return steps.any { it is SwapHistoryStep.OnChain && it.execution?.needsRecovery == true }
    }

    private fun <T> Flow<T>.trackOnChain(identities: (T) -> List<SwapHistoryItemId>): Flow<T> =
        // Advancing the XCM block cursor invalidates the Room query without changing the displayed record.
        distinctUntilChanged().transformLatest { snapshot ->
            emit(snapshot)
            val ids = identities(snapshot)
            if (ids.isEmpty()) return@transformLatest
            while (true) {
                for (id in ids) {
                    recoveryInteractor.reconcile(id.metaAccountId, id.swapId).onFailure {
                        Log.w("SwapHistory", "Could not refresh the saved on-chain execution", it)
                    }
                }
                delay(12.seconds)
            }
        }
}
