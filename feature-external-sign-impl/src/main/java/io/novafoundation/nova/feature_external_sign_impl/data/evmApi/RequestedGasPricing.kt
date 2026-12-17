package io.novafoundation.nova.feature_external_sign_impl.data.evmApi

import io.novasama.substrate_sdk_android.hash.isPositive
import io.novafoundation.nova.common.utils.isNonNegative
import io.novafoundation.nova.common.utils.decodeEvmQuantity
import io.novafoundation.nova.feature_external_sign_api.model.signPayload.evm.EvmTransaction
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import java.math.BigInteger

private val TYPE_2 = 2.toBigInteger()

sealed interface RequestedGasPricing {

    object Automatic : RequestedGasPricing

    class Legacy(val price: BigInteger?) : RequestedGasPricing

    class Dynamic(val cap: BigInteger?, val priority: BigInteger?) : RequestedGasPricing
}

internal fun EvmTransaction.Struct.requestedPricing(): RequestedGasPricing {
    val envelope = type?.decodeEvmQuantity()
    val legacyPrice = gasPrice?.decodePrice()
    val cap = maxFeePerGas?.decodePrice()
    val priority = maxPriorityFeePerGas?.decodePrice()

    require(!hasUnsupportedFields) { "Transaction contains unsupported envelope fields" }
    require(envelope == null || envelope == BigInteger.ZERO || envelope == TYPE_2) { "Unsupported transaction type" }
    if (envelope == TYPE_2 || cap != null || priority != null) {
        require(envelope != BigInteger.ZERO && legacyPrice == null) { "Cannot mix legacy and EIP-1559 fees" }
        require(cap == null || priority == null || priority <= cap) { "Priority fee exceeds fee cap" }
        return RequestedGasPricing.Dynamic(cap = cap, priority = priority)
    }

    if (envelope == BigInteger.ZERO || legacyPrice?.isPositive() == true) return RequestedGasPricing.Legacy(legacyPrice)
    return RequestedGasPricing.Automatic
}

private fun String.decodePrice(): BigInteger = decodeEvmQuantity().also {
    require(it.isNonNegative && it.bitLength() <= 256) { "Invalid EVM gas price" }
}

internal fun RequestedGasPricing.requireSupported(forceLegacy: Boolean) {
    require(!forceLegacy || this !is RequestedGasPricing.Dynamic) { "Network requires legacy transactions" }
}

internal fun RequestedGasPricing.matches(pricing: GasPricing): Boolean = when (this) {
    RequestedGasPricing.Automatic -> true
    is RequestedGasPricing.Legacy -> pricing is GasPricing.Legacy && (price == null || price == pricing.gasPrice)
    is RequestedGasPricing.Dynamic -> {
        pricing is GasPricing.Eip1559 && (cap == null || cap == pricing.maxFeePerGas) &&
            (priority == null || priority == pricing.maxPriorityFeePerGas)
    }
}
