package io.novafoundation.nova.feature_swap_impl.data.exchanger

import com.google.gson.annotations.SerializedName
import java.util.Date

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
    // Preserve the difference between a missing delay and an explicit zero when decoding with Gson.
    @SerializedName("pollAfterSeconds")
    private val pollingDelay: Int? = pollAfterSeconds

    val pollAfterSeconds: Int
        get() = pollingDelay ?: throw ExchangerAIncompleteOrder(orderId)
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
    val createdAt: Date?,
    val updatedAt: Date?
) {
    class Amount(val expected: String?, val actual: String?)
    class Refund(val amount: String?, val txHash: String?)
}
