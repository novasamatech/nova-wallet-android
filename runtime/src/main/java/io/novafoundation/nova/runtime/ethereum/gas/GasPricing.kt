package io.novafoundation.nova.runtime.ethereum.gas

import java.math.BigInteger

sealed interface GasPricing {

    val expectedFeePerGas: BigInteger

    val maxFeePerGas: BigInteger

    data class Legacy(val gasPrice: BigInteger) : GasPricing {

        override val expectedFeePerGas: BigInteger
            get() = gasPrice

        override val maxFeePerGas: BigInteger
            get() = gasPrice
    }

    data class Eip1559(
        val maxPriorityFeePerGas: BigInteger,
        override val maxFeePerGas: BigInteger,
        override val expectedFeePerGas: BigInteger
    ) : GasPricing {

        companion object {

            private val MIN_PRIORITY_FEE_PER_GAS = 1_000_000.toBigInteger() // 0.001 gwei

            fun fromBaseFee(baseFeePerGas: BigInteger, suggestedPriorityFeePerGas: BigInteger): Eip1559 {
                val priorityFee = suggestedPriorityFeePerGas.coerceAtLeast(MIN_PRIORITY_FEE_PER_GAS)

                return Eip1559(
                    maxPriorityFeePerGas = priorityFee,
                    maxFeePerGas = baseFeePerGas * 2.toBigInteger() + priorityFee,
                    expectedFeePerGas = baseFeePerGas + priorityFee
                )
            }
        }
    }
}
