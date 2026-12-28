package io.novafoundation.nova.feature_swap_impl.domain.history

data class SwapStepReference(
    val swapId: String,
    val stepId: String,
    val order: Order = Order.Create,
) {

    sealed interface Order {

        data object Create : Order

        data class RetryCreation(val previousAttemptId: String) : Order

        data class Existing(val orderId: String) : Order
    }
}
