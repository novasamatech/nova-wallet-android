package io.novafoundation.nova.core_db.model.operation

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import java.math.BigInteger

@Entity(
    tableName = "evm_transfer_tracking",
    primaryKeys = ["chainId", "hash"],
    indices = [Index("status")]
)
data class EvmTransferTrackingLocal(
    val chainId: String,
    val hash: String,
    val sender: String,
    val nonce: BigInteger?,
    val submittedAt: Long,
    val status: OperationBaseLocal.Status = OperationBaseLocal.Status.PENDING,
    val fee: BigInteger? = null,
    val blockHash: String? = null,
    val blockNumber: BigInteger? = null,
    val recipient: String? = null,
    @ColumnInfo(defaultValue = "'NORMAL'") val purpose: Purpose = Purpose.NORMAL,
    @ColumnInfo(defaultValue = "0") val dropped: Boolean = false,
    val signedBytes: String? = null
) {

    enum class Purpose { NORMAL, GIFT_FUNDING, GIFT_SPEND, SWAP_DEPOSIT }
}
