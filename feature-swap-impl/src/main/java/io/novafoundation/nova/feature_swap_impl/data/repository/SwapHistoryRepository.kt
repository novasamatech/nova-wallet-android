package io.novafoundation.nova.feature_swap_impl.data.repository

import android.util.Log
import io.novafoundation.nova.common.data.storage.Preferences
import io.novafoundation.nova.common.utils.forEachAsync
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.core_db.model.SwapLocal
import io.novafoundation.nova.core_db.model.SwapWithDetails
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.data.SwapSource
import io.novafoundation.nova.feature_swap_impl.data.activeExchangeIds
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderRepository
import io.novafoundation.nova.feature_swap_impl.data.fees.SwapPaidFeeSource
import io.novafoundation.nova.feature_swap_impl.data.hasActiveSwap
import io.novafoundation.nova.feature_swap_impl.data.mapSwapFeeToLocal
import io.novafoundation.nova.feature_swap_impl.data.mapSwapHistoryRecordFromLocal
import io.novafoundation.nova.feature_swap_impl.data.mapSwapStepsToCreateParams
import io.novafoundation.nova.feature_swap_impl.data.mapSwapStepsToLocal
import io.novafoundation.nova.feature_swap_impl.domain.history.CreateSwapHistoryEntryParams
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistorySnapshot
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalCoroutinesApi::class)
class SwapHistoryRepository @Inject constructor(
    private val swapSource: SwapSource,
    private val orderRepository: ExchangerAOrderRepository,
    private val chainRegistry: ChainRegistry,
    private val paidFeeSource: SwapPaidFeeSource,
    private val preferences: Preferences,
) {

    @Throws(IllegalStateException::class)
    suspend fun save(params: CreateSwapHistoryEntryParams) {
        val swap = SwapLocal(
            metaId = params.metaAccountId,
            id = params.id,
            amountIn = params.amountIn.toPlainString(),
            estimatedAmountOut = params.estimatedAmountOut.toPlainString(),
            createdAt = params.confirmedAt,
            requestedAmount = params.requestedAmount.toPlainString(),
            specifiedIn = params.direction == SwapDirection.SPECIFIED_IN,
            slippage = params.slippage,
            confirmedFees = params.fees.map(::mapSwapFeeToLocal),
        )
        val steps = mapSwapStepsToLocal(params)
        swapSource.save(swap, steps)
    }

    @Throws(IllegalStateException::class)
    suspend fun steps(metaAccountId: Long, swapId: String): List<CreateSwapHistoryEntryParams.Step> {
        val saved = swapSource.findSwap(swapId) ?: return emptyList()
        check(saved.swap.metaId == metaAccountId)
        return mapSwapStepsToCreateParams(saved.steps)
    }

    fun observeHasActiveSwap(metaAccountId: Long): Flow<Boolean> = swapSource.observeStepStatuses(metaAccountId)
        .combine(viewedIds(activeKey(metaAccountId))) { steps, viewed -> steps.hasActiveSwap(excluding = viewed) }
        .distinctUntilChanged()

    fun observeViewedContinuations(metaAccountId: Long): Flow<Set<String>> = viewedIds(continuationKey(metaAccountId))

    fun markHistoryViewed(metaAccountId: Long, active: Set<String>, resumable: Set<String>) {
        updateViewedIds(activeKey(metaAccountId), active)
        updateViewedIds(continuationKey(metaAccountId), resumable)
    }

    private fun updateViewedIds(key: String, ids: Set<String>) {
        if (preferences.getStringSet(key) != ids) preferences.putStringSet(key, ids)
    }

    private fun viewedIds(key: String): Flow<Set<String>> = preferences.keyFlow(key).map { preferences.getStringSet(key) }

    private fun activeKey(metaAccountId: Long) = "swap.history.viewed.active.$metaAccountId"

    private fun continuationKey(metaAccountId: Long) = "swap.history.viewed.continuations.$metaAccountId"

    fun observeActiveExchanges(metaAccountId: Long): Flow<List<SwapHistoryRecord>> = swapSource.observeStepStatuses(metaAccountId)
        .map { it.activeExchangeIds() }
        .distinctUntilChanged()
        .flatMapLatest { ids ->
            if (ids.isEmpty()) return@flatMapLatest flowOf(emptyList())

            combine(ids.map { observeDetails(metaAccountId, it) }) { records -> records.filterNotNull() }
        }

    fun observeHistory(metaAccountId: Long): Flow<SwapHistorySnapshot> =
        swapSource.observeHistory(metaAccountId).flatMapLatest { swaps ->
            if (swaps.isEmpty()) {
                flowOf(SwapHistorySnapshot(records = emptyList(), orderKeys = emptySet()))
            } else {
                combine(swaps.map(::observeRecord)) { records ->
                    val keys = records.flatMap { it.createdOrderKeys() }.toSet()
                    SwapHistorySnapshot(records = records.toList(), orderKeys = keys)
                }
            }
        }

    fun observeDetails(metaAccountId: Long, swapId: String): Flow<SwapHistoryRecord?> =
        swapSource.observeSwap(metaAccountId, swapId).flatMapLatest { saved ->
            if (saved == null) flowOf(null) else observeRecord(saved)
        }

    suspend fun refreshPaidFees(record: SwapHistoryRecord, positions: List<Int>) {
        val id = record.id
        val saved = swapSource.findSwap(id.swapId) ?: return
        if (saved.swap.metaId != id.metaAccountId) return

        val steps = saved.steps.filter { it.position in positions }
        steps.forEachAsync { step ->
            runCatchingCancellable {
                val payments = withTimeoutOrNull(36.seconds) {
                    paidFeeSource.paidFees(step, saved.swap.confirmedFees, record.externalExecution)
                }
                if (payments == null) {
                    Log.w("SwapHistory", "Timed out waiting for fees on step ${step.position}")
                } else if (payments.isNotEmpty()) {
                    swapSource.recordPaidFees(id.metaAccountId, id.swapId, payments)
                }
            }.onFailure {
                Log.w("SwapHistory", "Could not refresh fees for step ${step.position} (${step.type})", it)
            }
        }
    }

    private fun observeRecord(saved: SwapWithDetails): Flow<SwapHistoryRecord> {
        val orders = saved.orderLinks.map { link ->
            val key = OrderAttemptKey(metaAccountId = link.metaId, attemptId = OrderAttemptId.fromString(link.orderAttemptId))
            orderRepository.observeHistoryState(key).map { state ->
                state?.let {
                    link.stepId to SwapHistoryStep.ExchangerA.OrderAttempt(attemptIndex = link.attemptIndex, key = key, state = it)
                }
            }
        }
        val attemptsByStep = if (orders.isEmpty()) {
            flowOf(emptyMap())
        } else {
            combine(orders) { attempts ->
                attempts.filterNotNull().groupBy(
                    keySelector = { it.first },
                    valueTransform = { it.second }
                )
            }
        }
        return combine(
            attemptsByStep,
            chainRegistry.chainsById
        ) { attempts, chains -> mapSwapHistoryRecordFromLocal(saved, attempts, chains) }
    }
}
