package io.novafoundation.nova.core_db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.Submission
import kotlinx.coroutines.flow.Flow

private const val FIND_ATTEMPT = "SELECT * FROM exchanger_a_orders WHERE metaId = :metaId AND reviewId = :reviewId"

@Dao
abstract class ExchangerAOrderDao {

    @Query(FIND_ATTEMPT)
    abstract suspend fun find(metaId: Long, reviewId: String): ExchangerAOrderLocal?

    @Query(FIND_ATTEMPT)
    abstract fun observe(metaId: Long, reviewId: String): Flow<ExchangerAOrderLocal?>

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
    suspend fun recordSignedHash(metaId: Long, reviewId: String, signedHash: String) {
        check(updateSignedSubmission(metaId, reviewId, signedHash, Submission.State.BROADCASTING) == 1) { "Missing external swap submission" }
    }

    @Query(
        """UPDATE exchanger_a_orders SET submission_transactionHash = :signedHash, submission_state = :newState
            WHERE metaId = :metaId AND reviewId = :reviewId AND submission_state IS NOT NULL"""
    )
    protected abstract suspend fun updateSignedSubmission(metaId: Long, reviewId: String, signedHash: String, newState: Submission.State): Int

    @Throws(IllegalStateException::class)
    suspend fun updateSubmissionState(metaId: Long, reviewId: String, newState: Submission.State) {
        check(updateSubmissionStateRow(metaId, reviewId, newState) == 1) { "Missing external swap submission" }
    }

    @Query(
        """UPDATE exchanger_a_orders SET submission_state = :newState
            WHERE metaId = :metaId AND reviewId = :reviewId AND submission_state IS NOT NULL"""
    )
    protected abstract suspend fun updateSubmissionStateRow(metaId: Long, reviewId: String, newState: Submission.State): Int

    @Query("DELETE FROM exchanger_a_orders WHERE metaId = :metaId AND reviewId = :reviewId AND created_orderId IS NULL")
    abstract suspend fun deletePendingAttempt(metaId: Long, reviewId: String)
}
