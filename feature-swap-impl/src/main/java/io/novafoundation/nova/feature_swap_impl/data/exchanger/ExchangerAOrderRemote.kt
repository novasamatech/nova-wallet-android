package io.novafoundation.nova.feature_swap_impl.data.exchanger

import com.google.gson.annotations.SerializedName
import java.io.IOException

class ExchangerAOrderRequest(
    val from: ExchangerAAssetReference,
    val to: ExchangerAAssetReference,
    val payAmount: String,
    val payoutAddress: String,
    val refundAddress: String
)

class ExchangerACreatedOrderRemote(
    val orderId: String,
    val state: String,
    pollAfterSeconds: Int,
    val depositAddress: String,
    val payAmount: String,
    val receiveAmount: String,
    val payoutAddress: String,
    val refundAddress: String
) {
    // Gson defaults a missing Int to zero, which is also a valid delay for a completed order.
    @SerializedName("pollAfterSeconds")
    private val pollingDelay: Int? = pollAfterSeconds

    val pollAfterSeconds: Int
        get() = pollingDelay ?: throw IOException("Missing pollAfterSeconds in order creation response")
}

class ExchangerAOrderStatusRemote(
    val orderId: String,
    val state: String,
    val pollAfterSeconds: Int?,
    val payAmount: Amount,
    val receiveAmount: Amount,
    val depositAddress: String?,
    val payoutAddress: String?,
    val refundAddress: String?,
    val depositTxHash: String?,
    val payoutTxHash: String?,
    val refund: Refund,
    val createdAt: String?,
    val updatedAt: String?
) {
    class Amount(val expected: String?, val actual: String?)
    class Refund(val amount: String?, val txHash: String?)
}
