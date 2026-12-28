package io.novafoundation.nova.feature_external_sign_impl.data.evmApi

import com.google.gson.Gson
import io.novafoundation.nova.feature_external_sign_api.model.signPayload.evm.EvmTransaction
import io.novafoundation.nova.feature_external_sign_api.model.signPayload.evm.EvmTransactionJson
import io.novafoundation.nova.runtime.ethereum.gas.GasPriceProvider
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.web3j.crypto.transaction.type.Transaction1559
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.Request
import org.web3j.protocol.core.Response
import org.web3j.protocol.core.methods.response.EthBlock
import org.web3j.protocol.core.methods.response.EthMaxPriorityFeePerGas
import java.math.BigInteger
import java.util.concurrent.CompletableFuture

class EvmApiPricingTest {

    private val networkPricing = GasPricing.Eip1559.fromBaseFee(106_500_000.toBigInteger(), BigInteger.ZERO)

    private val gasPriceProvider = RecordingGasPriceProvider(networkPricing)

    private val web3 = mock(Web3j::class.java)

    private val api: EvmApi = Web3JEvmApi(web3, chainId = 1, shouldShutdown = false, gasPriceProvider = gasPriceProvider)

    @Test
    fun `uses Nova type 2 pricing when the request omits a gas price or passes zero`() = runBlocking {
        for (requestedGasPrice in listOf(null, "0x0")) {
            val formed = formTransaction(requested = request(price = requestedGasPrice).requestedPricing())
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

        val formed = formTransaction(requested = request(price = "0x" + siteGasPrice.toString(16)).requestedPricing())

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

    @Test
    fun `forms type 2 with the requested cap and preserves explicit zero tip`() = runBlocking {
        stubBaseFee("0x19")
        val json = """{"type":"0x2","from":"from","to":"to","maxFeePerGas":"0x28","maxPriorityFeePerGas":"0x0","accessList":[]}"""
        val requested = Gson().fromJson(json, EvmTransactionJson::class.java).toTransaction().requestedPricing()
        val quote = formTransaction(requested = requested)
        assertEquals(
            GasPricing.Eip1559(
                maxPriorityFeePerGas = BigInteger.ZERO,
                maxFeePerGas = 40.toBigInteger(),
                expectedFeePerGas = 25.toBigInteger()
            ),
            quote.gasPricing
        )

        val signedTerms = formTransaction(gasPricing = quote.gasPricing, requested = requested).transaction.transaction as Transaction1559
        assertEquals(40.toBigInteger(), signedTerms.maxFeePerGas)
        assertEquals(BigInteger.ZERO, signedTerms.maxPriorityFeePerGas)
        assertEquals(0, gasPriceProvider.requestCount)
    }

    @Test
    fun `fills only missing dynamic fields without exceeding an explicit cap`() = runBlocking {
        stubBaseFee("0x19")
        doReturn(completed(EthMaxPriorityFeePerGas().apply { result = "0x100" })).`when`(web3).ethMaxPriorityFeePerGas()
        val capped = formTransaction(requested = request(cap = "0x20").requestedPricing()).gasPricing
        assertEquals(
            GasPricing.Eip1559(
                maxPriorityFeePerGas = 32.toBigInteger(),
                maxFeePerGas = 32.toBigInteger(),
                expectedFeePerGas = 32.toBigInteger()
            ),
            capped
        )
        val tipped = formTransaction(requested = request(priority = "0x1").requestedPricing()).gasPricing
        assertEquals(
            GasPricing.Eip1559(
                maxPriorityFeePerGas = BigInteger.ONE,
                maxFeePerGas = 51.toBigInteger(),
                expectedFeePerGas = 26.toBigInteger()
            ),
            tipped
        )
    }

    @Test
    fun `both RPC gas aliases parse and a populated access list is rejected`() {
        for (gasField in listOf("gas", "gasLimit")) {
            val json = """{"from":"from","to":"to","$gasField":"0x5208","accessList":[{"address":"0x1","storageKeys":[]}]}"""
            val request = Gson().fromJson(json, EvmTransactionJson::class.java).toTransaction()
            assertEquals("0x5208", request.gas)
            assertTrue(runCatching { request.requestedPricing() }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test
    fun `cannot infer an ordinary transfer by discarding blob or authorization fields`() {
        for (unsupported in listOf(""""maxFeePerBlobGas":"0x10"""", """"authorizationList":[]""", """"blobVersionedHashes":[]""")) {
            val json = """{"from":"from","to":"to",$unsupported}"""
            val parsed = Gson().fromJson(json, EvmTransactionJson::class.java).toTransaction()
            assertTrue(runCatching { parsed.requestedPricing() }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test
    fun `rejects conflicts and unsupported envelopes before creating a transaction`() {
        val invalid = listOf(
            request(price = "0x0", cap = "0x8"),
            request(type = "0x0", priority = "0x1"),
            request(type = "0x3"),
            request(cap = "0x1", priority = "0x2"),
            request(type = "0x2", hasUnsupportedFields = true)
        )
        invalid.forEach { assertTrue(runCatching { it.requestedPricing() }.isFailure) }
        val dynamic = request(type = "0x2").requestedPricing()
        assertTrue(runCatching { dynamic.requireSupported(forceLegacy = true) }.isFailure)
        verifyNoInteractions(web3)
    }

    @Test
    fun `does not downgrade explicitly dynamic requests on pre London chains`() = runBlocking {
        stubBaseFee(null)
        val result = runCatching { formTransaction(requested = request(cap = "0x10", priority = "0x1").requestedPricing()) }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, gasPriceProvider.requestCount)
    }

    @Test
    fun `refuses a confirmed quote that would replace the requested caps`() = runBlocking {
        val requested = request(cap = "0x28", priority = "0x0").requestedPricing()
        val result = runCatching { formTransaction(requested = requested, gasPricing = networkPricing) }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        verifyNoInteractions(web3)
    }

    private fun stubBaseFee(baseFee: String?) {
        val block = EthBlock.Block().apply { setBaseFeePerGas(baseFee) }
        val response = EthBlock().apply { result = block }
        doReturn(completed(response)).`when`(web3).ethGetBlockByNumber(DefaultBlockParameterName.LATEST, false)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Response<*>> completed(response: T): Request<*, T> {
        val rpc = mock(Request::class.java) as Request<*, T>
        `when`(rpc.sendAsync()).thenReturn(CompletableFuture.completedFuture(response))
        return rpc
    }

    private fun request(
        price: String? = null,
        cap: String? = null,
        priority: String? = null,
        type: String? = null,
        hasUnsupportedFields: Boolean = false,
    ) = EvmTransaction.Struct(
        gas = null,
        gasPrice = price,
        from = "from",
        to = "to",
        data = null,
        value = null,
        nonce = null,
        type = type,
        maxFeePerGas = cap,
        maxPriorityFeePerGas = priority,
        hasUnsupportedFields = hasUnsupportedFields
    )

    private suspend fun formTransaction(
        requested: RequestedGasPricing = RequestedGasPricing.Automatic,
        gasPricing: GasPricing? = null
    ): FormedEvmTransaction {
        return api.formTransaction(
            fromAddress = "0x1111111111111111111111111111111111111111",
            toAddress = "0x2222222222222222222222222222222222222222",
            data = null,
            value = null,
            nonce = BigInteger.ZERO,
            gasLimit = 21_000.toBigInteger(),
            gasPricing = gasPricing,
            requestedPricing = requested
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
