package io.novafoundation.nova.feature_swap_api.presentation.model

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import java.math.BigInteger

/** Only the signed gas terms and estimate. Swap assets are resolved by ID on restoration. */
sealed interface SwapGasPayload : Parcelable {

    val gasLimit: BigInteger

    @Parcelize
    data class Legacy(
        override val gasLimit: BigInteger,
        val gasPrice: BigInteger,
    ) : SwapGasPayload

    @Parcelize
    data class Eip1559(
        override val gasLimit: BigInteger,
        val maxPriorityFeePerGas: BigInteger,
        val maxFeePerGas: BigInteger,
        val expectedFeePerGas: BigInteger,
    ) : SwapGasPayload
}
