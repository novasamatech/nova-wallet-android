package io.novafoundation.nova.core.ethereum

import java.math.BigInteger
import org.web3j.utils.Numeric
import org.web3j.protocol.core.Response
import org.web3j.protocol.core.methods.response.TransactionReceipt

private val JOVIAN_SCALAR_MULTIPLIER = BigInteger.valueOf(100)

private val ISTHMUS_SCALAR_DIVISOR = BigInteger.valueOf(1_000_000)

class OpStackReceipt : TransactionReceipt() {

    var l1Fee: String? = null

    var operatorFeeScalar: String? = null

    var operatorFeeConstant: String? = null

    fun totalFee(jovian: Boolean): BigInteger {
        val scalar = operatorFeeScalar?.let(Numeric::decodeQuantity) ?: BigInteger.ZERO
        val constant = operatorFeeConstant?.let(Numeric::decodeQuantity) ?: BigInteger.ZERO
        val scaled = gasUsed * scalar
        val operatorFee = constant + if (jovian) scaled * JOVIAN_SCALAR_MULTIPLIER else scaled / ISTHMUS_SCALAR_DIVISOR
        return gasUsed * Numeric.decodeQuantity(effectiveGasPrice) + Numeric.decodeQuantity(checkNotNull(l1Fee)) + operatorFee
    }

    class RpcResponse : Response<OpStackReceipt>()
}
