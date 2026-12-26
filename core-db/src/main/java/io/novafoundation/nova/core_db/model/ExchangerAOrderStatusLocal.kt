package io.novafoundation.nova.core_db.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

@Entity(
    tableName = "exchanger_a_order_statuses",
    foreignKeys = [
        ForeignKey(entity = ExchangerAOrderLocal::class, parentColumns = ["created_orderId"], childColumns = ["orderId"], onDelete = ForeignKey.CASCADE)
    ]
)
data class ExchangerAOrderStatusLocal(
    @PrimaryKey val orderId: String,
    val state: State,
    val depositClosed: Boolean,
    val pollAfterSeconds: Int?,
    val expectedPayAmount: String?,
    val expectedReceiveAmount: String?,
    val actualPayAmount: String?,
    val actualReceiveAmount: String?,
    val refundAmount: String?,
    val depositTxHash: String?,
    val payoutTxHash: String?,
    val refundTxHash: String?,
    val createdAt: Long?,
    val updatedAt: Long?,
) {
    enum class State(val storageKey: String) {
        AWAITING_DEPOSIT("awaiting_deposit"),
        CONFIRMING("confirming"),
        EXCHANGING("exchanging"),
        COMPLETED("completed"),
        REFUNDED("refunded"),
        FAILED("failed"),
        ON_HOLD("on_hold"),
        EXPIRED("expired"),
        UNKNOWN("unknown")
    }
}
