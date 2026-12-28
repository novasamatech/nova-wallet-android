package io.novafoundation.nova.feature_external_sign_api.model.signPayload.evm

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

sealed class EvmTransaction : Parcelable {
    @Parcelize
    class Struct(
        val gas: String?,
        val gasPrice: String?,
        val from: String,
        val to: String,
        val data: String?,
        val value: String?,
        val nonce: String?,
        val type: String? = null,
        val maxFeePerGas: String? = null,
        val maxPriorityFeePerGas: String? = null,
        val hasUnsupportedFields: Boolean = false,
    ) : EvmTransaction()

    @Parcelize
    class Raw(val rawContent: String) : EvmTransaction()
}
