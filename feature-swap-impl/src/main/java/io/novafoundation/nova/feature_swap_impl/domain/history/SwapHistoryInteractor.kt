package io.novafoundation.nova.feature_swap_impl.domain.history

import android.util.Log
import io.novafoundation.nova.feature_swap_impl.data.repository.SwapHistoryRepository
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecutionTracker
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlin.time.Duration.Companion.seconds

class SwapHistoryInteractor @Inject constructor(
    private val historyRepository: SwapHistoryRepository,
    private val executionTracker: ExternalSwapExecutionTracker,
    private val recoveryInteractor: SwapOnChainRecoveryInteractor,
) {

    fun hasActiveSwapFlow(metaAccountId: Long): Flow<Boolean> = historyRepository.observeHistory(metaAccountId)
        .map { snapshot -> snapshot.records.any { it.isActive } }
        .distinctUntilChanged()

    fun observeHistory(metaAccountId: Long): Flow<List<SwapHistoryRecord>> =
        executionTracker.trackWhileVisible(historyRepository.observeHistory(metaAccountId)) { snapshot ->
            snapshot.orderKeys
        }
            .map { it.records }
            .trackOnChain { records -> records.filter { it.needsRecovery() }.map { it.id } }

    fun observeDetails(metaAccountId: Long, swapId: String): Flow<SwapHistoryRecord?> =
        executionTracker.trackWhileVisible(historyRepository.observeDetails(metaAccountId, swapId)) { record ->
            record?.createdOrderKeys().orEmpty()
        }.trackOnChain { record -> listOfNotNull(record?.takeIf { it.needsRecovery() }?.id) }

    private fun SwapHistoryRecord.needsRecovery(): Boolean = steps.filterIsInstance<SwapHistoryStep.OnChain>().any { step ->
        val state = step.execution?.state
        val unresolved = state == SwapStepExecution.State.SubmissionUnknown || state == SwapStepExecution.State.OriginExecuted
        step.execution?.signedHash != null && unresolved || state == SwapStepExecution.State.Signing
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
