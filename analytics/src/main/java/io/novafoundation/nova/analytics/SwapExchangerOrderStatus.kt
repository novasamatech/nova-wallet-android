package io.novafoundation.nova.analytics

enum class SwapExchangerOrderStatus(val value: String) {
    COMPLETED("completed"),
    REFUNDED("refunded"),
    FAILED("failed"),
    EXPIRED("expired")
}
