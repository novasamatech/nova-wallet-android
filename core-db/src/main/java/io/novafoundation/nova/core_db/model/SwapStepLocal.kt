package io.novafoundation.nova.core_db.model

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(
    tableName = "swap_steps",
    primaryKeys = ["swapId", "id"],
    foreignKeys = [
        ForeignKey(
            entity = SwapLocal::class,
            parentColumns = ["id"],
            childColumns = ["swapId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["swapId", "position"], unique = true),
        Index(value = ["execution_sessionId"], unique = true),
        Index(value = ["execution_destinationChainId", "execution_messageId"], unique = true),
    ]
)
data class SwapStepLocal(
    val swapId: String,
    val id: String,
    val position: Int,
    val type: Type,
    val route: List<SwapRouteEdgeLocal>,
    @Embedded(prefix = "execution_") val execution: SwapStepExecutionLocal? = null,
) {

    enum class Type { ON_CHAIN, EXCHANGER_A }
}
