package io.novafoundation.nova.analytics

enum class SwapRouteKind(val value: String) {
    ON_CHAIN("on_chain"),
    EXCHANGER("exchanger"),
    MIXED("mixed");

    companion object {

        fun from(stepCount: Int, hasExchanger: Boolean): SwapRouteKind = when {
            !hasExchanger -> ON_CHAIN
            stepCount > 1 -> MIXED
            else -> EXCHANGER
        }
    }
}
