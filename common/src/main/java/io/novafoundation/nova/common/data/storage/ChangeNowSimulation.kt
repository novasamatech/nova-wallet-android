package io.novafoundation.nova.common.data.storage

enum class ChangeNowSimulation(val storageKey: String) {
    DISABLED("DISABLED"),
    COMPLETED("COMPLETED"),
    REFUNDED("REFUNDED"),
    FAILED("FAILED"),
    ON_HOLD("ON_HOLD"),
    EXPIRED("EXPIRED"),
    UNKNOWN("UNKNOWN"),
    BELOW_MINIMUM("BELOW_MINIMUM"),
    ABOVE_MAXIMUM("ABOVE_MAXIMUM"),
    WARNING("WARNING"),
    QUOTE_WITHOUT_DETAILS("QUOTE_WITHOUT_DETAILS"),
    PAIR_UNAVAILABLE("PAIR_UNAVAILABLE"),
    INVALID_ADDRESS("INVALID_ADDRESS"),
    ORDER_NOT_FOUND("ORDER_NOT_FOUND"),
    RATE_LIMITED("RATE_LIMITED"),
    PROVIDER_UNAVAILABLE("PROVIDER_UNAVAILABLE"),
    UPSTREAM_UNAVAILABLE("UPSTREAM_UNAVAILABLE"),
    UPSTREAM_INVALID_RESPONSE("UPSTREAM_INVALID_RESPONSE"),
    SLOW("SLOW"),

    // A saved test may outlive support for its scenario. It must never become a live order.
    UNSUPPORTED("UNSUPPORTED");

    companion object {

        val selectable = entries.filterNot { it == UNSUPPORTED }

        fun fromStorageKey(key: String): ChangeNowSimulation = selectable.firstOrNull { it.storageKey == key } ?: UNSUPPORTED
    }
}
