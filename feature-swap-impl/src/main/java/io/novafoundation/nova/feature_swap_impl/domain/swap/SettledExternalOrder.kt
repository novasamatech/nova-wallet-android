package io.novafoundation.nova.feature_swap_impl.domain.swap

/** The provider's final answer. It is produced once, when the saved order first becomes final. */
data class SettledExternalOrder(
    val swapId: String,
    val result: Result,
    val depositSent: Boolean,
    val durationMillis: Long?,
) {

    enum class Result {
        COMPLETED, REFUNDED, FAILED, EXPIRED
    }
}
