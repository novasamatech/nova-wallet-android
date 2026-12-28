package io.novafoundation.nova.core_db.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(
    tableName = "swap_exchanger_a_order_links",
    primaryKeys = ["metaId", "orderAttemptId"],
    foreignKeys = [
        ForeignKey(
            entity = ExchangerAOrderLocal::class,
            parentColumns = ["metaId", "orderAttemptId"],
            childColumns = ["metaId", "orderAttemptId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = SwapLocal::class,
            parentColumns = ["id"],
            childColumns = ["swapId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = SwapStepLocal::class,
            parentColumns = ["swapId", "id"],
            childColumns = ["swapId", "stepId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["metaId", "swapId"]),
        Index(value = ["swapId", "stepId"])
    ]
)
data class SwapExchangerAOrderLinkLocal(
    val metaId: Long,
    val orderAttemptId: String,
    val swapId: String,
    val stepId: String,
    val attemptIndex: Int = 0,
)
