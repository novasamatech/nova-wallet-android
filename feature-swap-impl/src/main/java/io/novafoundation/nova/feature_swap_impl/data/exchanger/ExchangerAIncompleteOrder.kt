package io.novafoundation.nova.feature_swap_impl.data.exchanger

import java.io.IOException

internal class ExchangerAIncompleteOrder(
    val orderId: String,
    val orderKey: String? = null,
) : IOException("Incomplete order creation response")
