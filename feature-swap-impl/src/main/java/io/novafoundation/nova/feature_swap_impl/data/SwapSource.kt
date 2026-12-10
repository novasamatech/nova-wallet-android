package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.core_db.dao.SwapDao
import io.novafoundation.nova.core_db.dao.OperationDao
import io.novafoundation.nova.core_db.dao.ExchangerAOrderDao
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal
import io.novafoundation.nova.core_db.model.operation.OperationLocal
import io.novafoundation.nova.core_db.model.SwapExchangerAOrderLinkLocal
import io.novafoundation.nova.core_db.model.SwapLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import javax.inject.Inject

class SwapSource @Inject constructor(
    private val swapDao: SwapDao,
    private val operationDao: OperationDao,
    private val orderDao: ExchangerAOrderDao,
) {

    @Throws(IllegalStateException::class)
    suspend fun save(swap: SwapLocal, steps: List<SwapStepLocal>) = swapDao.saveSwap(swap, steps)

    @Throws(IllegalStateException::class)
    suspend fun addExchangerAAttempt(attempt: ExchangerAOrderLocal, swapId: String, stepId: String): Boolean {
        var inserted = false
        orderDao.runInTransaction {
            inserted = orderDao.insertIfAbsent(attempt)
            swapDao.linkOrder(
                SwapExchangerAOrderLinkLocal(
                    metaId = attempt.metaId,
                    orderAttemptId = attempt.orderAttemptId,
                    swapId = swapId,
                    stepId = stepId,
                )
            )
        }
        return inserted
    }

    fun observeHistory(metaAccountId: Long) = swapDao.observeHistory(metaAccountId)

    fun observeSwap(metaAccountId: Long, swapId: String) = swapDao.observeSwap(metaAccountId, swapId)

    suspend fun findSwap(swapId: String) = swapDao.findSwap(swapId)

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
