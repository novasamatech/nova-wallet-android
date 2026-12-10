package io.novafoundation.nova.feature_external_sign_impl.data.evmApi

import io.novafoundation.nova.runtime.ethereum.gas.GasPriceProvider
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.web3j.crypto.transaction.type.Transaction1559
import org.web3j.protocol.Web3j
import java.math.BigInteger

class EvmApiPricingTest {

    private val networkPricing = GasPricing.Eip1559.fromBaseFee(106_500_000.toBigInteger(), BigInteger.ZERO)

    private val gasPriceProvider = RecordingGasPriceProvider(networkPricing)

    private val web3 = mock(Web3j::class.java)

    private val api: EvmApi = Web3JEvmApi(web3, chainId = 1, shouldShutdown = false, gasPriceProvider = gasPriceProvider)

    @Test
    fun `uses Nova type 2 pricing when the request omits a gas price or passes zero`() = runBlocking {
        for (requestedGasPrice in listOf(null, BigInteger.ZERO)) {
            val formed = formTransaction(requestedGasPrice = requestedGasPrice)
            val transaction = formed.transaction.transaction as Transaction1559

            assertEquals(networkPricing, formed.gasPricing)
            assertEquals(1L, transaction.chainId)
            assertEquals(networkPricing.maxFeePerGas, transaction.maxFeePerGas)
            assertEquals(networkPricing.maxPriorityFeePerGas, transaction.maxPriorityFeePerGas)
        }
    }

    @Test
    fun `preserves a positive site gas price on a legacy transaction`() = runBlocking {
        val siteGasPrice = 9_000_000_000.toBigInteger()

        val formed = formTransaction(requestedGasPrice = siteGasPrice)

        assertTrue(formed.transaction.type.isLegacy)
        assertEquals(siteGasPrice, formed.transaction.gasPrice)
        assertEquals(0, gasPriceProvider.requestCount)
    }

    @Test
    fun `reuses the confirmed caps at signing time without a new price request`() = runBlocking {
        val confirmedPricing = GasPricing.Eip1559.fromBaseFee(100_000_000.toBigInteger(), BigInteger.ZERO)

        val formed = formTransaction(gasPricing = confirmedPricing)
        val transaction = formed.transaction.transaction as Transaction1559

        assertEquals(confirmedPricing.maxFeePerGas, transaction.maxFeePerGas)
        assertEquals(confirmedPricing.maxPriorityFeePerGas, transaction.maxPriorityFeePerGas)
        assertEquals(0, gasPriceProvider.requestCount)
    }

    private suspend fun formTransaction(requestedGasPrice: BigInteger? = null, gasPricing: GasPricing? = null): FormedEvmTransaction {
        return api.formTransaction(
            fromAddress = "0x1111111111111111111111111111111111111111",
            toAddress = "0x2222222222222222222222222222222222222222",
            data = null,
            value = null,
            nonce = BigInteger.ZERO,
            gasLimit = 21_000.toBigInteger(),
            gasPricing = gasPricing,
            requestedGasPrice = requestedGasPrice
        )
    }

    private class RecordingGasPriceProvider(private val pricing: GasPricing) : GasPriceProvider {

        var requestCount = 0
            private set

        override suspend fun getGasPricing(): GasPricing {
            requestCount++
            return pricing
        }
    }
}
