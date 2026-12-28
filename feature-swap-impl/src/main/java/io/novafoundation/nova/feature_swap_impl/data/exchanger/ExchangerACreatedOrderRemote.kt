package io.novafoundation.nova.feature_swap_impl.data.exchanger

import com.google.gson.annotations.SerializedName

class ExchangerACreatedOrderRemote(
    val orderId: String,
    val orderKey: String,
    val state: String,
    pollAfterSeconds: Int,
    val depositAddress: String,
    val payAmount: String,
    val receiveAmount: String,
    val payoutAddress: String,
    val refundAddress: String
) {
    // Preserve the difference between a missing delay and an explicit zero when decoding with Gson.
    @SerializedName("pollAfterSeconds")
    private val pollingDelay: Int? = pollAfterSeconds

    @get:Throws(ExchangerAIncompleteOrder::class)
    val pollAfterSeconds: Int
        get() = pollingDelay ?: throw ExchangerAIncompleteOrder(orderId = orderId, orderKey = orderKey)
}
