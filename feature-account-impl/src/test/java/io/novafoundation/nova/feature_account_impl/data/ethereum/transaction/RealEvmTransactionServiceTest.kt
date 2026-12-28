package io.novafoundation.nova.feature_account_impl.data.ethereum.transaction

import org.web3j.protocol.core.methods.response.EthCall
import org.web3j.protocol.core.methods.request.Transaction
import io.novafoundation.nova.test_shared.eq
import org.web3j.crypto.Hash
import io.novafoundation.nova.common.base.errors.SigningCancelledException
import io.novafoundation.nova.core.ethereum.Web3Api
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransactionBuilding
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.TransactionOrigin
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.data.signer.NovaSigner
import io.novafoundation.nova.feature_account_api.data.signer.SignerProvider
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.runtime.ext.ChainIds
import io.novafoundation.nova.runtime.ethereum.EvmRpcException
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.ethereum.gas.RealGasPriceProviderFactory
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.ext.evmChainIdOrNull
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain.Node.ConnectionType
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.whenever
import io.novasama.substrate_sdk_android.runtime.extrinsic.signer.SignedRaw
import io.novasama.substrate_sdk_android.runtime.extrinsic.signer.SignerPayloadRaw
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.Request
import org.web3j.protocol.core.Response
import org.web3j.protocol.core.methods.response.EthEstimateGas
import org.web3j.protocol.core.methods.response.EthGasPrice
import org.web3j.protocol.core.methods.response.EthGetTransactionCount
import java.math.BigInteger
import java.net.SocketTimeoutException
import java.util.concurrent.CompletableFuture
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class RealEvmTransactionServiceTest {

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val chain = mock(Chain::class.java)

    private val asset = mock(Chain.Asset::class.java)

    private val api = mock(Web3Api::class.java)

    private val signers = mock(SignerProvider::class.java)

    private val wallet = mock(MetaAccount::class.java)

    private val sender = ByteArray(20) { 1 }

    private val origin = TransactionOrigin.Wallet(wallet)

    private val transfer: EvmTransactionBuilding = { nativeTransfer(BigInteger.ONE, ByteArray(20) { 2 }) }

    private val fee = EvmFee(
        gasLimit = 21_000.toBigInteger(),
        gasPricing = GasPricing.Legacy(BigInteger.TEN),
        submissionOrigin = SubmissionOrigin.singleOrigin(sender),
        asset = asset
    )

    private val service = RealEvmTransactionService(
        accountRepository = mock(AccountRepository::class.java),
        chainRegistry = chainRegistry,
        signerProvider = signers,
        gasPriceProviderFactory = RealGasPriceProviderFactory(chainRegistry),
        watcher = EvmTransactionWatcher(chainRegistry),
    )

    @Test
    fun `strict deposit estimate stops waiting for a gas price and cancels the RPC`() = runTest {
        stubConnection()
        val price = CompletableFuture<EthGasPrice>()
        doReturn(request(price)).`when`(api).ethGasPrice()

        val result = runCatching { service.calculateFee(chain.id, origin, fallbackGasLimit = null, transfer) }

        assertTrue(result.exceptionOrNull() is SocketTimeoutException)
        assertEquals(15_000L, testScheduler.currentTime)
        assertTrue(price.isCancelled)
        verify(api, never()).ethEstimateGas(any())
        verifyNoInteractions(signers)
    }

    @Test
    fun `gas price and limit share the deadline and timeout never substitutes fallback gas`() = runTest {
        stubConnection()
        val price = CompletableFuture<EthGasPrice>()
        val limit = CompletableFuture<EthEstimateGas>()
        doReturn(request(price)).`when`(api).ethGasPrice()
        doReturn(request(limit)).`when`(api).ethEstimateGas(any())
        launch {
            delay(12.seconds)
            price.complete(EthGasPrice().apply { result = "0xa" })
        }

        val result = service.signTransaction(chain.id, presetFee = null, origin = origin, building = transfer)

        assertTrue(result.exceptionOrNull() is SocketTimeoutException)
        assertEquals(15_000L, testScheduler.currentTime)
        assertTrue(limit.isCancelled)
        verifyNoInteractions(signers)
    }

    @Test
    fun `only an RPC rejection with an explicit fallback can use default gas`() = runTest {
        stubConnection()
        val price = CompletableFuture.completedFuture(EthGasPrice().apply { result = "0xa" })
        val limit = CompletableFuture<EthEstimateGas>().apply { completeExceptionally(EvmRpcException(-32000, "unknown account")) }
        doReturn(request(price)).`when`(api).ethGasPrice()
        doReturn(request(limit)).`when`(api).ethEstimateGas(any())

        val strict = runCatching { service.calculateFee(chain.id, origin, fallbackGasLimit = null, transfer) }
        val estimated = service.calculateFee(chain.id, origin, fallbackGasLimit = fee.gasLimit, transfer)

        assertTrue(strict.exceptionOrNull() is EvmRpcException)
        assertEquals(fee, estimated)
    }

    @Test
    fun `stalled pending nonce fails before signing with the reviewed fee`() = runTest {
        val nonce = stubNonce()

        val result = service.signTransaction(chain.id, fee, origin, building = transfer)

        assertTrue(result.exceptionOrNull() is SocketTimeoutException)
        assertEquals(15_000L, testScheduler.currentTime)
        assertTrue(nonce.isCancelled)
        verify(api, never()).ethGasPrice()
        verifyNoInteractions(signers)
    }

    @Test
    fun `the caller deadline cancels the pending read instead of returning a signing failure`() = runTest {
        val nonce = stubNonce()
        val result = runCatching {
            withTimeout(2.seconds) {
                service.signTransaction(chain.id, fee, origin, building = transfer)
                error("Caller cancellation must propagate")
            }
        }

        assertTrue(result.exceptionOrNull() is TimeoutCancellationException)
        assertEquals(2_000L, testScheduler.currentTime)
        assertTrue(nonce.isCancelled)
        verifyNoInteractions(signers)
    }

    @Test
    fun `waiting for the signer outlasts the RPC deadline`() = runTest {
        stubNonce().complete(EthGetTransactionCount().apply { result = "0x1" })
        val signer = object : NovaSigner by mock(NovaSigner::class.java) {
            override suspend fun signRaw(payload: SignerPayloadRaw): SignedRaw {
                delay(60.seconds)
                throw SigningCancelledException()
            }
        }
        whenever(signers.rootSignerFor(wallet)).thenReturn(signer)

        val result = service.signTransaction(chain.id, fee, origin, building = transfer)

        assertTrue(result.exceptionOrNull() is SigningCancelledException)
        assertEquals(60_000L, testScheduler.currentTime)
        verify(api, never()).ethSendRawTransaction(any())
    }

    @Test
    fun `Base adds oracle estimates to execution without changing the signing price`() = runTest {
        stubConnection()
        whenever(chain.id).thenReturn(ChainIds.BASE)
        val baseChainId = requireNotNull(chain.evmChainIdOrNull())
        whenever(chain.addressPrefix).thenReturn(baseChainId.toInt())
        whenever(chainRegistry.getChain(chain.id)).thenReturn(chain)
        whenever(chainRegistry.getEthereumApi(chain.id, ConnectionType.HTTPS)).thenReturn(api)
        val nonce = EthGetTransactionCount().apply { result = "0x2" }
        val price = EthGasPrice().apply { result = "0xa" }
        val limit = EthEstimateGas().apply { result = "0x5208" }
        val senderAddress = chain.addressOf(sender)
        doReturn(request(CompletableFuture.completedFuture(nonce))).`when`(api)
            .ethGetTransactionCount(senderAddress, DefaultBlockParameterName.PENDING)
        doReturn(request(CompletableFuture.completedFuture(price))).`when`(api).ethGasPrice()
        doReturn(request(CompletableFuture.completedFuture(limit))).`when`(api).ethEstimateGas(any())
        whenever(api.ethCall(any(), eq(DefaultBlockParameterName.LATEST))).thenAnswer { invocation ->
            val tx = invocation.getArgument<Transaction>(0)
            assertEquals("0x420000000000000000000000000000000000000F", tx.to)
            val cost = when (tx.data.take(10)) {
                Hash.sha3String("getL1Fee(bytes)").take(10) -> 25
                Hash.sha3String("getL1FeeUpperBound(uint256)").take(10) -> 46
                Hash.sha3String("getOperatorFee(uint256)").take(10) -> 2
                else -> error("Unexpected method")
            }
            request(CompletableFuture.completedFuture(EthCall().apply { result = "0x" + cost.toString(16).padStart(64, '0') }))
        }

        val estimated = service.calculateFee(chain.id, origin, fallbackGasLimit = null, transfer) as EvmFee
        assertEquals(fee.gasPricing, estimated.gasPricing)
        assertEquals(210_027.toBigInteger(), estimated.displayAmount)
        assertEquals(210_048.toBigInteger(), estimated.amount)
    }

    private suspend fun stubConnection() {
        whenever(chain.id).thenReturn("ethereum")
        whenever(chain.addressPrefix).thenReturn(1)
        whenever(chain.isEthereumBased).thenReturn(true)
        whenever(chain.forcesLegacyEvmTransactions).thenReturn(true)
        whenever(chain.assets).thenReturn(listOf(asset))
        whenever(wallet.accountIdIn(chain)).thenReturn(sender)
        whenever(chainRegistry.getChain(chain.id)).thenReturn(chain)
        whenever(chainRegistry.getEthereumApi(chain.id, ConnectionType.HTTPS)).thenReturn(api)
    }

    private suspend fun stubNonce(): CompletableFuture<EthGetTransactionCount> {
        stubConnection()
        val nonce = CompletableFuture<EthGetTransactionCount>()
        val senderAddress = chain.addressOf(sender)
        doReturn(request(nonce)).`when`(api).ethGetTransactionCount(senderAddress, DefaultBlockParameterName.PENDING)
        return nonce
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Response<*>> request(response: CompletableFuture<T>): Request<*, T> {
        val request = mock(Request::class.java) as Request<*, T>
        whenever(request.sendAsync()).thenReturn(response)
        return request
    }
}
