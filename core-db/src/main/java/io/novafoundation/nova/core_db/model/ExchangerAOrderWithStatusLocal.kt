package io.novafoundation.nova.core_db.model

import androidx.room.Embedded
import androidx.room.Relation

class ExchangerAOrderWithStatusLocal(
    @Embedded val order: ExchangerAOrderLocal,
    @Relation(parentColumn = "created_orderId", entityColumn = "orderId") val status: ExchangerAOrderStatusLocal?,
)
