package io.novafoundation.nova.core_db.model.operation

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import io.novafoundation.nova.core_db.model.AssetAndChainId

internal const val OPERATION_SOURCE_BLOCKCHAIN = 0
internal const val OPERATION_SOURCE_REMOTE = 1
internal const val OPERATION_SOURCE_APP = 2

internal const val OPERATION_STATUS_PENDING = 0
internal const val OPERATION_STATUS_COMPLETED = 1
internal const val OPERATION_STATUS_FAILED = 2

@Entity(
    tableName = "operations",
    primaryKeys = ["id", "address", "chainId", "assetId"],
)
data class OperationBaseLocal(
    val id: String,
    val address: String,
    @Embedded
    val assetId: AssetAndChainId,
    val time: Long,
    val status: Status,
    val source: Source,
    @ColumnInfo(index = true)
    val hash: String?,
) {

    enum class Source(val storedValue: Int) {
        BLOCKCHAIN(OPERATION_SOURCE_BLOCKCHAIN),
        REMOTE(OPERATION_SOURCE_REMOTE),
        APP(OPERATION_SOURCE_APP)
    }

    enum class Status(val storedValue: Int) {
        PENDING(OPERATION_STATUS_PENDING),
        COMPLETED(OPERATION_STATUS_COMPLETED),
        FAILED(OPERATION_STATUS_FAILED)
    }
}
