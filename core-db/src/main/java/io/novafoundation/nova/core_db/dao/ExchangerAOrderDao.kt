package io.novafoundation.nova.core_db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.Submission
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderWithStatus
import kotlinx.coroutines.flow.Flow

private const val FIND_ATTEMPT = "SELECT * FROM exchanger_a_orders WHERE metaId = :metaId AND orderAttemptId = :orderAttemptId"

private const val UNSIGNED_SUBMISSION = "submission_state = 'SIGNING' AND submission_transactionHash IS NULL"

private const val NO_PROVIDER_DEPOSIT = """NOT EXISTS (
    SELECT 1 FROM exchanger_a_order_statuses WHERE orderId = exchanger_a_orders.created_orderId
    AND depositClosed = 1
)"""

@Dao
abstract class ExchangerAOrderDao {

    @Transaction
    open suspend fun runInTransaction(action: suspend () -> Unit) = action()

    @Query(FIND_ATTEMPT)
    abstract suspend fun find(metaId: Long, orderAttemptId: String): ExchangerAOrderLocal?

    @Query(FIND_ATTEMPT)
    abstract fun observe(metaId: Long, orderAttemptId: String): Flow<ExchangerAOrderLocal?>

    @Transaction
    @Query(FIND_ATTEMPT)
    abstract fun observeWithStatus(metaId: Long, orderAttemptId: String): Flow<ExchangerAOrderWithStatus?>

    @Transaction
    @Query(FIND_ATTEMPT)
    abstract suspend fun findWithStatus(metaId: Long, orderAttemptId: String): ExchangerAOrderWithStatus?

    @Transaction
    @Query(
        """SELECT o.* FROM exchanger_a_orders AS o
            LEFT JOIN exchanger_a_order_statuses AS s ON o.created_orderId = s.orderId
            WHERE o.metaId = :metaId AND o.created_orderId IS NOT NULL
            ORDER BY COALESCE(o.createdAt, s.createdAt, o.reviewed_confirmedAt) DESC, o.orderAttemptId DESC"""
    )
    abstract fun observeHistory(metaId: Long): Flow<List<ExchangerAOrderWithStatus>>

    @Query(
        """SELECT o.metaId, o.orderAttemptId FROM exchanger_a_orders AS o
            LEFT JOIN exchanger_a_order_statuses AS s ON o.created_orderId = s.orderId
            WHERE o.created_orderId IS NOT NULL AND (s.state IS NULL OR s.state NOT IN (:finalStates))
            AND (o.submission_state IS NULL OR o.submission_state != 'REJECTED')"""
    )
    abstract suspend fun unfinishedAttempts(finalStates: List<ExchangerAOrderStatusLocal.State>): List<AttemptId>

    data class AttemptId(val metaId: Long, val orderAttemptId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun saveStatus(status: ExchangerAOrderStatusLocal)

    @Query(
        """UPDATE exchanger_a_orders SET submission_state = :newState
            WHERE metaId = :metaId AND orderAttemptId = :orderAttemptId AND submission_transactionHash = :hash
            AND submission_state IN (:fromStates)
            AND $NO_PROVIDER_DEPOSIT"""
    )
    abstract suspend fun reconcileSubmission(metaId: Long, orderAttemptId: String, hash: String, fromStates: List<Submission.State>, newState: Submission.State)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertRow(order: ExchangerAOrderLocal): Long

    suspend fun insertIfAbsent(order: ExchangerAOrderLocal): Boolean = insertRow(order) != -1L

    @Throws(IllegalStateException::class)
    suspend fun update(order: ExchangerAOrderLocal) {
        check(updateRow(order) == 1) { "Cannot update a missing external swap order" }
    }

    @Update
    protected abstract suspend fun updateRow(order: ExchangerAOrderLocal): Int

    @Throws(IllegalStateException::class)
    suspend fun recordSignedHash(metaId: Long, orderAttemptId: String, signedHash: String) {
        check(updateSignedSubmission(metaId, orderAttemptId, signedHash, Submission.State.BROADCASTING) == 1) { "Missing external swap submission" }
    }

    @Query(
        """UPDATE exchanger_a_orders SET submission_transactionHash = :signedHash, submission_state = :newState
            WHERE metaId = :metaId AND orderAttemptId = :orderAttemptId AND $UNSIGNED_SUBMISSION AND $NO_PROVIDER_DEPOSIT"""
    )
    protected abstract suspend fun updateSignedSubmission(metaId: Long, orderAttemptId: String, signedHash: String, newState: Submission.State): Int

    @Throws(IllegalStateException::class)
    suspend fun updateSubmissionState(metaId: Long, orderAttemptId: String, newState: Submission.State) {
        check(updateSubmissionStateRow(metaId, orderAttemptId, newState) == 1) { "Missing external swap submission" }
    }

    @Query(
        """UPDATE exchanger_a_orders SET submission_state =
            CASE WHEN submission_state IN ('SUBMITTED', 'REJECTED') THEN submission_state
                WHEN :newState = 'CANCELLED' AND NOT ($UNSIGNED_SUBMISSION) THEN submission_state
                ELSE :newState END
            WHERE metaId = :metaId AND orderAttemptId = :orderAttemptId AND submission_state IS NOT NULL"""
    )
    protected abstract suspend fun updateSubmissionStateRow(metaId: Long, orderAttemptId: String, newState: Submission.State): Int

    @Query("DELETE FROM exchanger_a_orders WHERE metaId = :metaId AND orderAttemptId = :orderAttemptId AND created_orderId IS NULL")
    abstract suspend fun deletePendingAttempt(metaId: Long, orderAttemptId: String)
}
