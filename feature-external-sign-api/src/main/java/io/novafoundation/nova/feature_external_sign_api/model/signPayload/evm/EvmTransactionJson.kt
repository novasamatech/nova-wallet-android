package io.novafoundation.nova.feature_external_sign_api.model.signPayload.evm

import com.google.gson.JsonArray
import com.google.gson.annotations.SerializedName

class EvmTransactionJson(
    @SerializedName("gas", alternate = ["gasLimit"])
    val gas: String?,
    val gasPrice: String?,
    val from: String,
    val to: String,
    val data: String?,
    val value: String?,
    val nonce: String?,
    val type: String?,
    val maxFeePerGas: String?,
    val maxPriorityFeePerGas: String?,
    val accessList: JsonArray?,
    val authorizationList: JsonArray?,
    val maxFeePerBlobGas: String?,
    val blobVersionedHashes: JsonArray?,
    val blobs: JsonArray?,
) {

    fun toTransaction() = EvmTransaction.Struct(
        gas = gas,
        gasPrice = gasPrice,
        from = from,
        to = to,
        data = data,
        value = value,
        nonce = nonce,
        type = type,
        maxFeePerGas = maxFeePerGas,
        maxPriorityFeePerGas = maxPriorityFeePerGas,
        hasUnsupportedFields = accessList?.any() == true || authorizationList != null ||
            maxFeePerBlobGas != null || blobVersionedHashes != null || blobs != null
    )
}
