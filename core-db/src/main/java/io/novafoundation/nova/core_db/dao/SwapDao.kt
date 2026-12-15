package io.novafoundation.nova.core_db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import io.novafoundation.nova.core_db.model.SwapExchangerAOrderLinkLocal
import io.novafoundation.nova.core_db.model.SwapLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.core_db.model.SwapWithDetails
import kotlinx.coroutines.flow.Flow

@Dao
abstract class SwapDao {

    @Transaction
    open suspend fun runInTransaction(action: suspend () -> Unit) = action()

    @Transaction
    @Query("SELECT * FROM swaps WHERE metaId = :metaId ORDER BY createdAt DESC, id DESC")
    abstract fun observeHistory(metaId: Long): Flow<List<SwapWithDetails>>

    @Transaction
    @Query("SELECT * FROM swaps WHERE metaId = :metaId AND id = :swapId")
    abstract fun observeSwap(metaId: Long, swapId: String): Flow<SwapWithDetails?>

    @Transaction
    @Query("SELECT * FROM swaps WHERE id = :swapId")
    abstract suspend fun findSwap(swapId: String): SwapWithDetails?

    @Query("SELECT * FROM swap_exchanger_a_order_links WHERE metaId = :metaId AND orderAttemptId = :orderAttemptId")
    abstract suspend fun findOrderLink(metaId: Long, orderAttemptId: String): SwapExchangerAOrderLinkLocal?

    @Transaction
    @Throws(IllegalStateException::class)
    open suspend fun saveSwap(swap: SwapLocal, steps: List<SwapStepLocal>) {
        check(steps.isNotEmpty() && steps.all { it.swapId == swap.id })
        val existing = findSwap(swap.id)
        if (existing != null) {
            val savedSteps = existing.steps.sortedBy { it.position }.map { it.copy(execution = null) }
            check(existing.swap.metaId == swap.metaId && savedSteps == steps) {
                "A saved swap cannot change owner or route"
            }
            return
        }
        check(steps.map { it.position } == steps.indices.toList())
        insertSwap(swap)
        insertSteps(steps)
    }

    @Transaction
    @Throws(IllegalStateException::class)
    open suspend fun linkOrder(link: SwapExchangerAOrderLinkLocal, expectedPreviousAttemptId: String? = null) {
        val saved = checkNotNull(findSwap(link.swapId))
        check(saved.swap.metaId == link.metaId) { "Swap and order must belong to the same wallet" }
        check(saved.steps.any { it.id == link.stepId && it.type == SwapStepLocal.Type.EXCHANGER_A })
        val latest = saved.orderLinks.filter { it.stepId == link.stepId }.maxByOrNull { it.attemptIndex }
        val existing = findOrderLink(link.metaId, link.orderAttemptId)
        if (existing != null) {
            check(latest == existing) { "The attempt has already been superseded" }
            check(existing.copy(attemptIndex = link.attemptIndex) == link) { "An order cannot move to a different swap step" }
            return
        }
        check(latest?.orderAttemptId == expectedPreviousAttemptId) { "Another review already claimed this step" }
        if (latest != null) {
            check(isUncreatedAttempt(latest.metaId, latest.orderAttemptId)) { "The previous attempt already has an order or a submission" }
        }
        val attemptIndex = latest?.attemptIndex?.plus(1) ?: 0
        insertOrderLink(link.copy(attemptIndex = attemptIndex))
    }

    @Query(
        """SELECT EXISTS(SELECT 1 FROM exchanger_a_orders
            WHERE metaId = :metaId AND orderAttemptId = :orderAttemptId
            AND created_orderId IS NULL AND submission_state IS NULL)"""
    )
    protected abstract suspend fun isUncreatedAttempt(metaId: Long, orderAttemptId: String): Boolean

    @Query("SELECT * FROM swap_steps WHERE swapId = :swapId AND id = :stepId")
    abstract suspend fun findStep(swapId: String, stepId: String): SwapStepLocal?

    @Query("SELECT * FROM swap_steps WHERE swapId = :swapId AND execution_sessionId = :sessionId")
    abstract suspend fun findStepBySession(swapId: String, sessionId: String): SwapStepLocal?

    @Transaction
    @Throws(IllegalStateException::class)
    open suspend fun updateExecution(expected: SwapStepLocal, updated: SwapStepLocal) {
        check(expected.copy(execution = updated.execution) == updated) { "Execution cannot change the saved route" }
        check(findStep(expected.swapId, expected.id) == expected) { "Swap execution changed before it was saved" }
        check(updateStep(updated) == 1) { "Swap step no longer exists" }
    }

    @Update
    protected abstract suspend fun updateStep(step: SwapStepLocal): Int

    @Insert
    protected abstract suspend fun insertSwap(swap: SwapLocal)

    @Insert
    protected abstract suspend fun insertSteps(steps: List<SwapStepLocal>)

    @Insert
    protected abstract suspend fun insertOrderLink(link: SwapExchangerAOrderLinkLocal)
}
