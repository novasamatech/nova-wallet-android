package io.novafoundation.nova.feature_swap_impl.domain.swap

import java.util.UUID

/** One execution owner across view recreation. Identical quotes can be separate swaps. */
class SwapSession internal constructor(
    internal val swapId: String = UUID.randomUUID().toString(),
    internal val orderAttemptId: OrderAttemptId = OrderAttemptId.create(),
    internal val start: Start = Start.New,
) {

    sealed interface Start {

        data object New : Start

        data class Continue(val firstStep: Int, val order: Order) : Start
    }

    sealed interface Order {

        data object New : Order

        data class Interrupted(val previousAttemptId: OrderAttemptId) : Order

        data object Unpaid : Order
    }
}
