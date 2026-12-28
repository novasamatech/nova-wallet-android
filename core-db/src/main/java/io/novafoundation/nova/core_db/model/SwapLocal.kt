package io.novafoundation.nova.core_db.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import io.novafoundation.nova.core_db.model.chain.account.MetaAccountLocal

@Entity(
    tableName = "swaps",
    primaryKeys = ["id"],
    foreignKeys = [
        ForeignKey(entity = MetaAccountLocal::class, parentColumns = ["id"], childColumns = ["metaId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index(value = ["metaId"])]
)
data class SwapLocal(
    val metaId: Long,
    val id: String,
    val amountIn: String,
    val estimatedAmountOut: String,
    val createdAt: Long?,
    val requestedAmount: String,
    val specifiedIn: Boolean,
    val slippage: Double,
    val confirmedFees: List<SwapFeeLocal>,
)
