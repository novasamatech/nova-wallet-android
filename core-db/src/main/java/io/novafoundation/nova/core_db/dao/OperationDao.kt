package io.novafoundation.nova.core_db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import io.novafoundation.nova.common.utils.mapNotNullToSet
import io.novafoundation.nova.core_db.model.operation.DirectRewardTypeLocal
import io.novafoundation.nova.core_db.model.operation.EvmTransferTrackingLocal
import io.novafoundation.nova.core_db.model.operation.ExtrinsicTypeLocal
import io.novafoundation.nova.core_db.model.operation.OPERATION_SOURCE_APP
import io.novafoundation.nova.core_db.model.operation.OPERATION_STATUS_PENDING
import io.novafoundation.nova.core_db.model.operation.OPERATION_STATUS_FAILED
import io.novafoundation.nova.core_db.model.operation.OPERATION_STATUS_COMPLETED
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal
import io.novafoundation.nova.core_db.model.operation.OperationJoin
import io.novafoundation.nova.core_db.model.operation.OperationLocal
import io.novafoundation.nova.core_db.model.operation.OperationTypeLocal
import io.novafoundation.nova.core_db.model.operation.PoolRewardTypeLocal
import io.novafoundation.nova.core_db.model.operation.SwapTypeLocal
import io.novafoundation.nova.core_db.model.operation.SwapOperationJoin
import io.novafoundation.nova.core_db.model.operation.TransferTypeLocal
import io.novafoundation.nova.core_db.model.operation.TransferOperationJoin
import kotlinx.coroutines.flow.Flow
import java.math.BigInteger

private const val ID_FILTER = "address = :address AND chainId = :chainId AND assetId = :chainAssetId"

// Retain the app's snapshot as a fallback if a remote refresh omits a tracked transfer.
private const val KEEP_TRACKED_APP_ROW = """
    NOT (source = $OPERATION_SOURCE_APP AND EXISTS (
        SELECT 1 FROM evm_transfer_tracking AS tracked WHERE tracked.chainId = operations.chainId AND tracked.hash = lower(operations.hash)
    ))
"""

private const val TRACKED_TRANSFER_STATUS = """
    CASE WHEN t.operationId IS NULL THEN o.status
        WHEN o.status = $OPERATION_STATUS_COMPLETED AND tracked.dropped = 1 THEN o.status
        WHEN tracked.status IN ($OPERATION_STATUS_COMPLETED, $OPERATION_STATUS_FAILED) THEN tracked.status
        ELSE o.status END
"""

private const val TRACKED_TRANSFER_FEE = """
    CASE WHEN o.status = $OPERATION_STATUS_COMPLETED AND tracked.dropped = 1 THEN t.fee
        ELSE coalesce(tracked.fee, t.fee) END
"""

private const val SHOW_ONE_TRACKED_TRANSFER = """
    NOT (o.source = $OPERATION_SOURCE_APP AND tracked.hash IS NOT NULL AND EXISTS (
        SELECT 1 FROM operations AS other_op
        INNER JOIN operation_transfers AS indexedTransfer
            ON indexedTransfer.operationId = other_op.id AND indexedTransfer.address = other_op.address
            AND indexedTransfer.chainId = other_op.chainId AND indexedTransfer.assetId = other_op.assetId
        WHERE other_op.address = o.address AND other_op.chainId = o.chainId AND other_op.assetId = o.assetId
            AND lower(other_op.hash) = tracked.hash AND other_op.source <> $OPERATION_SOURCE_APP
    ))
"""

@Dao
abstract class OperationDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertOperationBase(operation: OperationBaseLocal)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertTransferType(type: TransferTypeLocal)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertDirectRewardType(type: DirectRewardTypeLocal)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertPoolRewardType(type: PoolRewardTypeLocal)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertExtrinsicType(type: ExtrinsicTypeLocal)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertSwapType(type: SwapTypeLocal)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertOperationsBase(operations: List<OperationBaseLocal>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertTransferTypes(types: List<TransferTypeLocal>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertDirectRewardTypes(types: List<DirectRewardTypeLocal>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertPoolRewardTypes(types: List<PoolRewardTypeLocal>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertExtrinsicTypes(types: List<ExtrinsicTypeLocal>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertSwapTypes(types: List<SwapTypeLocal>)

    @Transaction
    open suspend fun insert(operation: OperationLocal) {
        insertOperationBase(operation.base)
        insertOperationType(operation.type)
        rememberIndexedSuccess(operation)
    }

    @Transaction
    open suspend fun insertPending(operation: OperationLocal) {
        val base = operation.base
        val hash = checkNotNull(base.hash)
        // A block or indexer update can arrive while the RPC response is still in flight.
        if (hasNetworkOperation(base.address, base.assetId.chainId, base.assetId.assetId, hash, OperationBaseLocal.Source.APP)) return

        insert(operation)
    }

    @Query("SELECT EXISTS(SELECT 1 FROM operations WHERE $ID_FILTER AND hash = :hash AND source != :appSource)")
    protected abstract suspend fun hasNetworkOperation(
        address: String,
        chainId: String,
        chainAssetId: Int,
        hash: String,
        appSource: OperationBaseLocal.Source,
    ): Boolean

    @Transaction
    open suspend fun insertAll(operations: List<OperationLocal>) {
        insertAllInternal(operations)
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertTransferTracking(tracking: EvmTransferTrackingLocal): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertOperationBaseIfAbsent(operation: OperationBaseLocal): Long

    @Query("SELECT EXISTS(SELECT 1 FROM operations WHERE chainId = :chainId AND lower(hash) = :hash)")
    protected abstract suspend fun hasOperation(chainId: String, hash: String): Boolean

    @Transaction
    open suspend fun reserveEvmDeposit(
        tracking: EvmTransferTrackingLocal,
        draft: OperationLocal,
        recordSignedHash: suspend () -> Unit,
    ): Boolean {
        // An existing transfer cannot be claimed by a second order, including a legacy transfer not yet tracked.
        if (hasOperation(tracking.chainId, tracking.hash) || insertTransferTracking(tracking) == -1L) return false

        check(insertOperationBaseIfAbsent(draft.base) != -1L) { "Conflicting EVM deposit history entry" }
        insertOperationType(draft.type)
        recordSignedHash()
        return true
    }

    @Transaction
    open suspend fun reserveEvmTransfer(tracking: EvmTransferTrackingLocal, draft: OperationLocal? = null): Boolean {
        val reserved = insertTransferTracking(tracking) != -1L
        if (!reserved) restoreTrackingDetails(tracking.chainId, tracking.hash, tracking.nonce, tracking.recipient, tracking.purpose)

        if (draft != null && insertOperationBaseIfAbsent(draft.base) != -1L) {
            insertOperationType(draft.type)
        }

        if (reserved) rememberIndexedSuccess(tracking.chainId, tracking.hash)
        return reserved
    }

    @Query(
        """
        DELETE FROM operations WHERE source = $OPERATION_SOURCE_APP AND status = $OPERATION_STATUS_PENDING
            AND chainId = :chainId AND lower(hash) = :hash AND id = 'evm:' || :hash
            AND EXISTS (SELECT 1 FROM evm_transfer_tracking WHERE chainId = :chainId AND hash = :hash AND status = $OPERATION_STATUS_PENDING)
        """
    )
    protected abstract suspend fun discardPendingEvmDraft(chainId: String, hash: String)

    @Query("DELETE FROM evm_transfer_tracking WHERE chainId = :chainId AND hash = :hash AND status = $OPERATION_STATUS_PENDING")
    protected abstract suspend fun discardPendingEvmTracking(chainId: String, hash: String): Int

    @Transaction
    open suspend fun discardRejectedEvmSubmission(chainId: String, hash: String, recordRejection: (suspend () -> Unit)? = null): Boolean {
        if (recordRejection != null && indexedSuccessfulTransfer(chainId, hash) != null) return false
        discardPendingEvmDraft(chainId, hash)
        if (discardPendingEvmTracking(chainId, hash) != 1) return false
        recordRejection?.invoke()
        return true
    }

    @Query(
        """
        UPDATE evm_transfer_tracking SET nonce = coalesce(nonce, :nonce), recipient = coalesce(recipient, :recipient),
            purpose = CASE WHEN purpose = 'NORMAL' THEN :purpose ELSE purpose END
        WHERE chainId = :chainId AND hash = :hash AND status = $OPERATION_STATUS_PENDING
            AND (purpose = 'NORMAL' OR purpose = :purpose)
            AND ((nonce IS NULL AND :nonce IS NOT NULL) OR (recipient IS NULL AND :recipient IS NOT NULL) OR purpose <> :purpose)
        """
    )
    protected abstract suspend fun restoreTrackingDetails(
        chainId: String,
        hash: String,
        nonce: BigInteger?,
        recipient: String?,
        purpose: EvmTransferTrackingLocal.Purpose
    )

    @Transaction
    open suspend fun adoptLegacyEvmTransfer(previous: TransferOperationJoin, operation: OperationLocal, tracking: EvmTransferTrackingLocal) {
        if (insertTransferTracking(tracking) == -1L) return

        insert(operation)
        rememberIndexedSuccess(tracking.chainId, tracking.hash)
        deleteLegacyPendingTransfer(previous.base.id, previous.base.address, tracking.chainId, previous.base.assetId.assetId)
    }

    @Query(
        """
        DELETE FROM operations WHERE id = :operationId AND $ID_FILTER
            AND source = $OPERATION_SOURCE_APP AND status = $OPERATION_STATUS_PENDING
        """
    )
    protected abstract suspend fun deleteLegacyPendingTransfer(operationId: String, address: String, chainId: String, chainAssetId: Int)

    @Query(
        """
        SELECT * FROM evm_transfer_tracking WHERE status = $OPERATION_STATUS_PENDING OR
            (status = $OPERATION_STATUS_COMPLETED AND blockHash IS NULL AND submittedAt >= strftime('%s', 'now', '-1 day') * 1000)
        """
    )
    abstract fun observePendingEvmTransfers(): Flow<List<EvmTransferTrackingLocal>>

    @Query("SELECT * FROM evm_transfer_tracking WHERE chainId = :chainId AND hash = :hash AND status <> $OPERATION_STATUS_PENDING")
    abstract fun observeResolvedEvmSubmission(chainId: String, hash: String): Flow<EvmTransferTrackingLocal?>

    @Query(
        """
        SELECT * FROM evm_transfer_tracking
        WHERE chainId = :chainId AND lower(sender) = lower(:sender) AND purpose = 'GIFT_SPEND' AND status = $OPERATION_STATUS_PENDING
        ORDER BY submittedAt DESC, hash LIMIT 1
        """
    )
    abstract suspend fun pendingEvmSubmission(chainId: String, sender: String): EvmTransferTrackingLocal?

    @Query(
        """
        SELECT * FROM evm_transfer_tracking WHERE chainId = :chainId AND lower(recipient) = lower(:recipient) AND purpose = 'GIFT_FUNDING'
        ORDER BY submittedAt DESC, hash LIMIT 1
        """
    )
    abstract fun observeGiftFunding(chainId: String, recipient: String): Flow<EvmTransferTrackingLocal?>

    @Query(
        """
        SELECT * FROM evm_transfer_tracking
        WHERE chainId = :chainId AND lower(sender) = lower(:sender) AND purpose = 'GIFT_SPEND' AND status = $OPERATION_STATUS_COMPLETED
        ORDER BY submittedAt DESC, hash LIMIT 1
        """
    )
    abstract fun observeSuccessfulGiftSpend(chainId: String, sender: String): Flow<EvmTransferTrackingLocal?>

    @Transaction
    open suspend fun reconcileIndexedPage(chainId: String, hashes: List<String>, confirmedFees: Map<String, BigInteger?>): List<EvmTransferTrackingLocal> {
        for (hash in hashes) {
            if (hash in confirmedFees) recordIndexedSuccess(chainId, hash, confirmedFees[hash])
        }
        return getResolvedEvmTransfers(chainId, hashes)
    }

    @Query("SELECT * FROM evm_transfer_tracking WHERE chainId = :chainId AND hash IN (:hashes) AND status <> $OPERATION_STATUS_PENDING")
    protected abstract suspend fun getResolvedEvmTransfers(chainId: String, hashes: List<String>): List<EvmTransferTrackingLocal>

    @Query(
        """
        SELECT o.assetId AS o_assetId, o.chainId AS o_chainId, o.id AS o_id, o.address AS o_address, o.time AS o_time,
            o.status AS o_status, o.source AS o_source, o.hash AS o_hash,
            t.amount AS t_amount, t.fee AS t_fee, t.sender AS t_sender, t.receiver AS t_receiver
        FROM operations AS o
        INNER JOIN operation_transfers AS t
            ON t.operationId = o.id AND t.assetId = o.assetId AND t.chainId = o.chainId AND t.address = o.address
        WHERE o.source = $OPERATION_SOURCE_APP AND o.status = $OPERATION_STATUS_PENDING AND o.hash IS NOT NULL
            AND NOT EXISTS (SELECT 1 FROM evm_transfer_tracking AS tracked WHERE tracked.chainId = o.chainId AND tracked.hash = lower(o.hash))
        """
    )
    abstract fun observeLegacyPendingTransfers(): Flow<List<TransferOperationJoin>>

    @Query(
        """
        UPDATE evm_transfer_tracking SET status = :status, dropped = :dropped,
            fee = CASE WHEN dropped THEN :fee ELSE coalesce(:fee, fee) END,
            blockHash = coalesce(:blockHash, blockHash), blockNumber = coalesce(:blockNumber, blockNumber)
        WHERE chainId = :chainId AND hash = :hash AND
            (status = $OPERATION_STATUS_PENDING OR (dropped = 1 AND :dropped = 0) OR
            (status = $OPERATION_STATUS_COMPLETED AND :status = $OPERATION_STATUS_COMPLETED AND blockHash IS NULL))
        """
    )
    protected abstract suspend fun recordEvmTransferOutcome(
        chainId: String,
        hash: String,
        status: OperationBaseLocal.Status,
        fee: BigInteger?,
        blockHash: String?,
        blockNumber: BigInteger?,
        dropped: Boolean
    )

    @Transaction
    open suspend fun resolveEvmTransfer(
        chainId: String,
        hash: String,
        status: OperationBaseLocal.Status,
        fee: BigInteger?,
        blockHash: String?,
        blockNumber: BigInteger?,
        dropped: Boolean = false
    ) {
        recordEvmTransferOutcome(chainId, hash, status, fee, blockHash, blockNumber, dropped)
        if (dropped) rememberIndexedSuccess(chainId, hash)
    }

    private suspend fun rememberIndexedSuccess(chainId: String, hash: String) {
        val transfer = indexedSuccessfulTransfer(chainId, hash) ?: return
        recordIndexedSuccess(chainId, hash, transfer.fee)
    }

    @Query(
        """
        SELECT t.* FROM operations AS o JOIN operation_transfers AS t
            ON t.operationId = o.id AND t.address = o.address AND t.chainId = o.chainId AND t.assetId = o.assetId
        WHERE o.chainId = :chainId AND lower(o.hash) = :hash AND o.status = $OPERATION_STATUS_COMPLETED AND o.source <> $OPERATION_SOURCE_APP
        ORDER BY t.fee IS NULL, o.time DESC LIMIT 1
        """
    )
    protected abstract suspend fun indexedSuccessfulTransfer(chainId: String, hash: String): TransferTypeLocal?

    // An indexer can enrich wallet history, but a swap deposit needs the receipt for its signed hash.
    @Query(
        """
        UPDATE evm_transfer_tracking SET status = $OPERATION_STATUS_COMPLETED, dropped = 0,
            fee = CASE WHEN dropped THEN :fee ELSE coalesce(fee, :fee) END
        WHERE chainId = :chainId AND hash = :hash AND purpose <> 'SWAP_DEPOSIT' AND (status = $OPERATION_STATUS_PENDING OR dropped = 1 OR
            (status = $OPERATION_STATUS_COMPLETED AND fee IS NULL AND :fee IS NOT NULL))
        """
    )
    protected abstract suspend fun recordIndexedSuccess(chainId: String, hash: String, fee: BigInteger?)

    @Query(
        """
        SELECT
        o.assetId as o_assetId, o.chainId o_chainId, o.id as o_id, o.address as o_address, o.time o_time,
        $TRACKED_TRANSFER_STATUS AS o_status, o.source o_source, o.hash as o_hash,
        t.amount as t_amount, $TRACKED_TRANSFER_FEE AS t_fee, t.sender as t_sender, t.receiver as t_receiver,
        tracked.blockHash AS evmBlockHash, tracked.blockNumber AS evmBlockNumber,
        e.contentType as e_contentType, e.module as e_module, e.call as e_call, e.fee as e_fee,
        rd.isReward as rd_isReward, rd.amount as rd_amount, rd.validator as rd_validator, rd.era as rd_era, rd.eventId as rd_eventId,
        rp.isReward as rp_isReward, rp.amount as rp_amount, rp.poolId as rp_poolId, rp.eventId as rp_eventId,
        s.fee_chainId as s_fee_chainId, s.fee_assetId as s_fee_assetId, s.fee_amount as s_fee_amount,
        s.assetIn_chainId as s_assetIn_chainId, s.assetIn_assetId as s_assetIn_assetId, s.assetIn_amount as s_assetIn_amount,
        s.assetOut_chainId as s_assetOut_chainId, s.assetOut_assetId as s_assetOut_assetId, s.assetOut_amount as s_assetOut_amount
        FROM operations as o
        LEFT JOIN operation_transfers as t ON t.operationId = o.id AND t.assetId = o.assetId AND t.chainId = o.chainId AND t.address = o.address
        LEFT JOIN operation_extrinsics as e ON e.operationId = o.id AND e.assetId = o.assetId AND e.chainId = o.chainId AND e.address = o.address
        LEFT JOIN operation_rewards_direct as rd ON rd.operationId = o.id AND rd.assetId = o.assetId AND rd.chainId = o.chainId AND rd.address = o.address
        LEFT JOIN operation_rewards_pool as rp ON rp.operationId = o.id AND rp.assetId = o.assetId AND rp.chainId = o.chainId AND rp.address = o.address
        LEFT JOIN operation_swaps as s ON s.operationId = o.id AND s.assetId = o.assetId AND s.chainId = o.chainId AND s.address = o.address
        LEFT JOIN evm_transfer_tracking AS tracked
            ON tracked.chainId = o.chainId AND tracked.hash = lower(o.hash) AND t.operationId IS NOT NULL
        WHERE o.address = :address AND o.chainId = :chainId AND o.assetId = :chainAssetId AND $SHOW_ONE_TRACKED_TRANSFER
        ORDER BY (CASE WHEN o_status = :statusUp THEN 0 ELSE 1 END), o.time DESC
        """
    )
    abstract fun observe(
        address: String,
        chainId: String,
        chainAssetId: Int,
        statusUp: OperationBaseLocal.Status = OperationBaseLocal.Status.PENDING
    ): Flow<List<OperationJoin>>

    @Query(
        """
        SELECT
        o.assetId as o_assetId, o.chainId o_chainId, o.id as o_id, o.address as o_address, o.time o_time,
        o.status as o_status, o.source o_source, o.hash as o_hash,
        s.fee_chainId as s_fee_chainId, s.fee_assetId as s_fee_assetId, s.fee_amount as s_fee_amount,
        s.assetIn_chainId as s_assetIn_chainId, s.assetIn_assetId as s_assetIn_assetId, s.assetIn_amount as s_assetIn_amount,
        s.assetOut_chainId as s_assetOut_chainId, s.assetOut_assetId as s_assetOut_assetId, s.assetOut_amount as s_assetOut_amount
        FROM operations AS o
        INNER JOIN operation_swaps AS s
            ON s.operationId = o.id AND s.assetId = o.assetId AND s.chainId = o.chainId AND s.address = o.address
        WHERE o.address = :address AND o.chainId = :chainId
        """
    )
    abstract fun observeSwapOperations(address: String, chainId: String): Flow<List<SwapOperationJoin>>

    @Query(
        """
        SELECT
        o.assetId as o_assetId, o.chainId o_chainId, o.id as o_id, o.address as o_address, o.time o_time,
        $TRACKED_TRANSFER_STATUS AS o_status, o.source o_source, o.hash as o_hash,
        t.amount as t_amount, $TRACKED_TRANSFER_FEE AS t_fee, t.sender as t_sender, t.receiver as t_receiver
        FROM operations AS o
        INNER JOIN operation_transfers AS t
            ON t.operationId = o.id AND t.assetId = o.assetId AND t.chainId = o.chainId AND t.address = o.address
        LEFT JOIN evm_transfer_tracking AS tracked ON tracked.chainId = o.chainId AND tracked.hash = lower(o.hash)
        WHERE o.address = :address AND o.chainId = :chainId AND $SHOW_ONE_TRACKED_TRANSFER
        """
    )
    abstract fun observeTransferOperations(address: String, chainId: String): Flow<List<TransferOperationJoin>>

    @Query(
        """
        SELECT * FROM operation_transfers
        WHERE address = :address AND chainId = :chainId AND assetId = :chainAssetId AND operationId = :operationId
        """
    )
    abstract suspend fun getTransferType(
        operationId: String,
        address: String,
        chainId: String,
        chainAssetId: Int
    ): TransferTypeLocal?

    @Transaction
    open suspend fun insertFromRemote(
        accountAddress: String,
        chainId: String,
        chainAssetId: Int,
        operations: List<OperationLocal>
    ) {
        clearBySource(accountAddress, chainId, chainAssetId, OperationBaseLocal.Source.REMOTE)

        val operationsWithHashes = operations.mapNotNullToSet { it.base.hash }
        if (operationsWithHashes.isNotEmpty()) {
            clearByHashes(accountAddress, chainId, chainAssetId, operationsWithHashes)
        }

        val oldestTime = operations.minOfOrNull { it.base.time }
        oldestTime?.let {
            clearOld(accountAddress, chainId, chainAssetId, oldestTime, OperationBaseLocal.Status.PENDING)
        }

        insertAllInternal(operations)
    }

    @Transaction
    open suspend fun insertFromBlockchain(
        accountAddress: String,
        chainId: String,
        chainAssetId: Int,
        operations: List<OperationLocal>,
    ) {
        val hashes = operations.mapNotNullToSet { it.base.hash }
        val remoteHashes = findHashesBySource(accountAddress, chainId, chainAssetId, hashes, OperationBaseLocal.Source.REMOTE).toSet()
        val updates = operations.filter { it.base.hash !in remoteHashes }
        clearHashesBySource(accountAddress, chainId, chainAssetId, hashes, OperationBaseLocal.Source.APP)
        insertAllInternal(updates)
    }

    @Query("SELECT hash FROM operations WHERE $ID_FILTER AND source = :source AND hash IN (:hashes)")
    protected abstract suspend fun findHashesBySource(
        address: String,
        chainId: String,
        chainAssetId: Int,
        hashes: Set<String>,
        source: OperationBaseLocal.Source,
    ): List<String>

    @Query("DELETE FROM operations WHERE $ID_FILTER AND source = :source AND hash IN (:hashes) AND $KEEP_TRACKED_APP_ROW")
    protected abstract suspend fun clearHashesBySource(
        address: String,
        chainId: String,
        chainAssetId: Int,
        hashes: Set<String>,
        source: OperationBaseLocal.Source,
    )

    @Query("DELETE FROM operations WHERE $ID_FILTER AND source = :source")
    protected abstract suspend fun clearBySource(
        address: String,
        chainId: String,
        chainAssetId: Int,
        source: OperationBaseLocal.Source
    ): Int

    @Query("DELETE FROM operations WHERE time < :minTime AND status != :pending AND $ID_FILTER AND $KEEP_TRACKED_APP_ROW")
    protected abstract suspend fun clearOld(
        address: String,
        chainId: String,
        chainAssetId: Int,
        minTime: Long,
        pending: OperationBaseLocal.Status,
    ): Int

    @Query("DELETE FROM operations WHERE $ID_FILTER AND hash in (:hashes) AND $KEEP_TRACKED_APP_ROW")
    protected abstract suspend fun clearByHashes(
        address: String,
        chainId: String,
        chainAssetId: Int,
        hashes: Set<String>
    ): Int

    private suspend fun insertOperationType(type: OperationTypeLocal) {
        when (type) {
            is ExtrinsicTypeLocal -> insertExtrinsicType(type)
            is DirectRewardTypeLocal -> insertDirectRewardType(type)
            is PoolRewardTypeLocal -> insertPoolRewardType(type)
            is SwapTypeLocal -> insertSwapType(type)
            is TransferTypeLocal -> insertTransferType(type)
            else -> {}
        }
    }

    private suspend fun insertAllInternal(operations: List<OperationLocal>) {
        insertOperationsBase(operations.map { it.base })
        insertOperationTypes(operations.map { it.type })
        operations.forEach { rememberIndexedSuccess(it) }
    }

    private suspend fun rememberIndexedSuccess(operation: OperationLocal) {
        val base = operation.base
        if (base.source != OperationBaseLocal.Source.APP && base.status == OperationBaseLocal.Status.COMPLETED && operation.type is TransferTypeLocal) {
            base.hash?.let { recordIndexedSuccess(base.assetId.chainId, it.lowercase(), operation.type.fee) }
        }
    }

    private suspend fun insertOperationTypes(types: List<OperationTypeLocal>) {
        val transfers = types.filterIsInstance<TransferTypeLocal>()
        val extrinsics = types.filterIsInstance<ExtrinsicTypeLocal>()
        val directRewards = types.filterIsInstance<DirectRewardTypeLocal>()
        val poolRewards = types.filterIsInstance<PoolRewardTypeLocal>()
        val swaps = types.filterIsInstance<SwapTypeLocal>()

        insertTransferTypes(transfers)
        insertExtrinsicTypes(extrinsics)
        insertDirectRewardTypes(directRewards)
        insertPoolRewardTypes(poolRewards)
        insertSwapTypes(swaps)
    }
}
