package io.novafoundation.nova.core_db.model

import androidx.room.Embedded
import androidx.room.Relation

class SwapWithDetails(
    @Embedded val swap: SwapLocal,
    @Relation(parentColumn = "id", entityColumn = "swapId") val steps: List<SwapStepLocal>,
    @Relation(parentColumn = "id", entityColumn = "swapId") val orderLinks: List<SwapExchangerAOrderLinkLocal>,
)
