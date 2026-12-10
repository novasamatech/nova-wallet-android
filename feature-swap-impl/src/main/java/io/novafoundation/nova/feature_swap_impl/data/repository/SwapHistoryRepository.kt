package io.novafoundation.nova.feature_swap_impl.data.repository

import io.novafoundation.nova.core_db.model.SwapLocal
import io.novafoundation.nova.core_db.model.SwapWithDetails
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.data.SwapSource
import io.novafoundation.nova.feature_swap_impl.data.mapSwapHistoryRecordFromLocal
import io.novafoundation.nova.feature_swap_impl.data.mapSwapStepsToCreateParams
import io.novafoundation.nova.feature_swap_impl.data.mapSwapStepsToLocal
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderRepository
import io.novafoundation.nova.feature_swap_impl.domain.history.CreateSwapHistoryEntryParams
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistorySnapshot
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.feature_swap_impl.data.mapSwapFeeToLocal
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

class SwapHistoryRepository @Inject constructor(
    private val swapSource: SwapSource,
    private val orderRepository: ExchangerAOrderRepository,
    private val chainRegistry: ChainRegistry,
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
