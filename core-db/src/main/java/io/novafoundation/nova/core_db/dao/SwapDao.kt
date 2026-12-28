package io.novafoundation.nova.core_db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import io.novafoundation.nova.core_db.model.SwapExchangerAOrderLinkLocal
import io.novafoundation.nova.core_db.model.SwapFeeLocal
import io.novafoundation.nova.core_db.model.SwapLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.core_db.model.SwapStepStatusJoin
import io.novafoundation.nova.core_db.model.SwapWithDetails
import kotlinx.coroutines.flow.Flow

@Dao
abstract class SwapDao {

    @Transaction
    open suspend fun runInTransaction(action: suspend () -> Unit) = action()

    @Transaction
    @Query("SELECT * FROM swaps WHERE metaId = :metaId ORDER BY createdAt DESC, id DESC")
    abstract fun observeHistory(metaId: Long): Flow<List<SwapWithDetails>>

    @Query(
        """SELECT step.swapId, step.position, step.type, step.execution_state AS executionState,
            attempt.orderAttemptId, attempt.created_orderId AS createdOrderId,
            attempt.created_blockReason AS blockReason, attempt.submission_state AS submissionState,
            status.state AS providerState, status.depositClosed
            FROM swaps AS swap
            JOIN swap_steps AS step ON step.swapId = swap.id
            LEFT JOIN swap_exchanger_a_order_links AS link ON link.swapId = step.swapId AND link.stepId = step.id
                AND link.attemptIndex = (SELECT MAX(latest.attemptIndex) FROM swap_exchanger_a_order_links AS latest
                    WHERE latest.swapId = step.swapId AND latest.stepId = step.id)
            LEFT JOIN exchanger_a_orders AS attempt ON attempt.metaId = swap.metaId
                AND attempt.metaId = link.metaId AND attempt.orderAttemptId = link.orderAttemptId
            LEFT JOIN exchanger_a_order_statuses AS status ON status.orderId = attempt.created_orderId
            WHERE swap.metaId = :metaId ORDER BY step.swapId, step.position"""
    )
    abstract fun observeStepStatuses(metaId: Long): Flow<List<SwapStepStatusJoin>>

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

    @Transaction
    open suspend fun recordPaidFees(metaId: Long, swapId: String, fees: List<SwapFeeLocal>) {
        val saved = findSwap(swapId) ?: return
        if (saved.swap.metaId != metaId) return

        val updated = saved.swap.confirmedFees.map { fee ->
            val matched = fees.singleOrNull { it.copy(payment = fee.payment) == fee }
            val payment = matched?.payment ?: return@map fee
            if (payment == fee.payment) return@map fee

            val step = saved.steps.single { it.position == fee.segmentIndex }
            val hash = when (step.type) {
                SwapStepLocal.Type.ON_CHAIN -> step.execution?.signedHash
                SwapStepLocal.Type.EXCHANGER_A -> latestDepositHash(metaId, swapId, step.id)
            }
            if (payment.transactionHash == hash) matched else fee
        }
        if (updated != saved.swap.confirmedFees) updateSwap(saved.swap.copy(confirmedFees = updated))
    }

    @Query(
        """SELECT attempt.submission_transactionHash FROM swap_exchanger_a_order_links AS link
            JOIN exchanger_a_orders AS attempt ON attempt.metaId = link.metaId AND attempt.orderAttemptId = link.orderAttemptId
            WHERE link.metaId = :metaId AND link.swapId = :swapId AND link.stepId = :stepId
            ORDER BY link.attemptIndex DESC LIMIT 1"""
    )
    protected abstract suspend fun latestDepositHash(metaId: Long, swapId: String, stepId: String): String?

    @Update
    protected abstract suspend fun updateSwap(swap: SwapLocal)

    @Update
    protected abstract suspend fun updateStep(step: SwapStepLocal): Int

    @Insert
    protected abstract suspend fun insertSwap(swap: SwapLocal)

    @Insert
    protected abstract suspend fun insertSteps(steps: List<SwapStepLocal>)

    @Insert
    protected abstract suspend fun insertOrderLink(link: SwapExchangerAOrderLinkLocal)
}
