package io.novafoundation.nova.runtime.ethereum.gas

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.Request
import org.web3j.protocol.core.Response
import org.web3j.protocol.core.methods.response.EthBlock
import org.web3j.protocol.core.methods.response.EthGasPrice
import org.web3j.protocol.core.methods.response.EthMaxPriorityFeePerGas
import org.web3j.utils.Numeric
import java.util.concurrent.CompletableFuture

class AutomaticGasPriceProviderTest {

    private val api = mock(Web3j::class.java)

    private val legacyProvider = LegacyGasPriceProvider(api)

    private val provider = AutomaticGasPriceProvider(api, legacyProvider)

    @Test
    fun `type 2 prices display and reserve from the latest block and tip floor`() = runBlocking {
        stubBaseFee(106_500_000)
        stubPriorityFee(EthMaxPriorityFeePerGas().apply { result = Numeric.encodeQuantity(6_232.toBigInteger()) })

        val price = provider.getGasPricing()

        assertEquals(GasPricing.Eip1559(1_000_000.toBigInteger(), 214_000_000.toBigInteger(), 107_500_000.toBigInteger()), price)
    }

    @Test
    fun `uses node tip above the floor`() = runBlocking {
        stubBaseFee(106_500_000)
        stubPriorityFee(EthMaxPriorityFeePerGas().apply { result = Numeric.encodeQuantity(2_000_000_000.toBigInteger()) })

        val price = provider.getGasPricing()

        assertEquals(GasPricing.Eip1559(2_000_000_000.toBigInteger(), 2_213_000_000.toBigInteger(), 2_106_500_000.toBigInteger()), price)
    }

    @Test
    fun `uses legacy gas price on chains without a block base fee`() = runBlocking {
        stubBaseFee(null)
        stubGasPrice(20_000_000_000)

        assertEquals(GasPricing.Legacy(20_000_000_000.toBigInteger()), provider.getGasPricing())
    }

    @Test
    fun `falls back to a valid legacy quote when priority fee RPC is unavailable`() = runBlocking {
        stubBaseFee(106_500_000)
        stubPriorityFee(EthMaxPriorityFeePerGas().apply { error = Response.Error(-32601, "method not found") })
        stubGasPrice(20_000_000_000)

        assertEquals(GasPricing.Legacy(20_000_000_000.toBigInteger()), provider.getGasPricing())
    }

    @Test
    fun `does not query the legacy price when cancelling`() = runBlocking {
        val request = requestWith(CompletableFuture.failedFuture<EthBlock>(CancellationException()))
        doReturn(request).`when`(api).ethGetBlockByNumber(DefaultBlockParameterName.LATEST, false)

        val result = runCatching { provider.getGasPricing() }

        assertTrue(result.exceptionOrNull() is CancellationException)
        verify(api).ethGetBlockByNumber(DefaultBlockParameterName.LATEST, false)
        verifyNoMoreInteractions(api)
    }

    private fun stubBaseFee(amount: Long?) {
        val block = EthBlock.Block()
        block.setBaseFeePerGas(amount?.let { Numeric.encodeQuantity(it.toBigInteger()) })
        val response = EthBlock().apply { result = block }
        doReturn(requestWith(CompletableFuture.completedFuture(response))).`when`(api).ethGetBlockByNumber(DefaultBlockParameterName.LATEST, false)
    }

    private fun stubPriorityFee(response: EthMaxPriorityFeePerGas) {
        doReturn(requestWith(CompletableFuture.completedFuture(response))).`when`(api).ethMaxPriorityFeePerGas()
    }

    private fun stubGasPrice(amount: Long) {
        val response = EthGasPrice().apply { result = Numeric.encodeQuantity(amount.toBigInteger()) }
        doReturn(requestWith(CompletableFuture.completedFuture(response))).`when`(api).ethGasPrice()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Response<*>> requestWith(response: CompletableFuture<T>): Request<*, T> {
        val request = mock(Request::class.java) as Request<*, T>
        `when`(request.sendAsync()).thenReturn(response)
        return request
    }
}
