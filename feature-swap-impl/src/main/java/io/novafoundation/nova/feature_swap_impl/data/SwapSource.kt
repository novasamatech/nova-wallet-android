package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.core_db.dao.SwapDao
import io.novafoundation.nova.core_db.dao.OperationDao
import io.novafoundation.nova.core_db.dao.ExchangerAOrderDao
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal
import io.novafoundation.nova.core_db.model.operation.OperationLocal
import io.novafoundation.nova.core_db.model.SwapExchangerAOrderLinkLocal
import io.novafoundation.nova.core_db.model.SwapFeeLocal
import io.novafoundation.nova.core_db.model.SwapLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepReference
import javax.inject.Inject

class SwapSource @Inject constructor(
    private val swapDao: SwapDao,
    private val operationDao: OperationDao,
    private val orderDao: ExchangerAOrderDao,
) {

    @Throws(IllegalStateException::class)
    suspend fun save(swap: SwapLocal, steps: List<SwapStepLocal>) = swapDao.saveSwap(swap, steps)

    @Throws(IllegalStateException::class)
    suspend fun addExchangerAAttempt(attempt: ExchangerAOrderLocal, step: SwapStepReference): Boolean {
        val expectedPreviousAttemptId = when (val order = step.order) {
            SwapStepReference.Order.Create -> null
            is SwapStepReference.Order.RetryCreation -> order.previousAttemptId
            is SwapStepReference.Order.Existing -> error("An existing order cannot start a new attempt")
        }
        val link = SwapExchangerAOrderLinkLocal(
            metaId = attempt.metaId,
            orderAttemptId = attempt.orderAttemptId,
            swapId = step.swapId,
            stepId = step.stepId,
        )
        var inserted = false
        orderDao.runInTransaction {
            inserted = orderDao.insertIfAbsent(attempt)
            swapDao.linkOrder(link, expectedPreviousAttemptId)
        }
        return inserted
    }

    suspend fun findOrderStep(key: OrderAttemptKey): SwapStepLocal? {
        val link = swapDao.findOrderLink(key.metaAccountId, key.attemptId.value) ?: return null
        return swapDao.findStep(link.swapId, link.stepId)
    }

    fun observeHistory(metaAccountId: Long) = swapDao.observeHistory(metaAccountId)

    fun observeStepStatuses(metaAccountId: Long) = swapDao.observeStepStatuses(metaAccountId)

    fun observeSwap(metaAccountId: Long, swapId: String) = swapDao.observeSwap(metaAccountId, swapId)

    suspend fun findSwap(swapId: String) = swapDao.findSwap(swapId)

    suspend fun recordPaidFees(metaAccountId: Long, swapId: String, fees: List<SwapFeeLocal>) {
        swapDao.recordPaidFees(metaId = metaAccountId, swapId = swapId, fees = fees)
    }

    suspend fun findStepBySession(swapId: String, sessionId: String) = swapDao.findStepBySession(swapId, sessionId)

    @Throws(IllegalStateException::class)
    suspend fun saveSubmission(expected: SwapStepLocal, updated: SwapStepLocal, operations: List<OperationLocal>) {
        swapDao.runInTransaction {
            swapDao.updateExecution(expected, updated)
            operationDao.insertAll(operations)
        }
    }

    @Throws(IllegalStateException::class)
    suspend fun updateExecution(expected: SwapStepLocal, updated: SwapStepLocal) = swapDao.updateExecution(expected, updated)
}
