package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.common.data.network.runtime.model.SignedBlock.Block.Header
import io.novafoundation.nova.common.data.network.subquery.SubQueryNodes
import io.novafoundation.nova.common.data.network.subquery.SubQueryResponse
import io.novafoundation.nova.common.utils.Precision
import io.novafoundation.nova.core.ethereum.Web3Api
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.feature_swap_impl.data.SwapTransactionBlockSource
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSource
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.AssetHistory
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.realtime.RealtimeHistoryUpdate
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.WalletRepository
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation
import io.novafoundation.nova.runtime.ethereum.contract.erc20.Erc20Queries
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain.Node.ConnectionType
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.runtime.network.rpc.RpcCalls
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.eq
import java.math.BigInteger
import java.util.concurrent.CompletableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.Request
import org.web3j.protocol.core.Response
import org.web3j.protocol.core.methods.response.EthBlock
import org.web3j.protocol.core.methods.response.EthGetTransactionCount
import org.web3j.protocol.core.methods.response.EthGetTransactionReceipt
import org.web3j.protocol.core.methods.response.EthTransaction
import org.web3j.protocol.core.methods.response.Log
import org.web3j.protocol.core.methods.response.Transaction
import org.web3j.protocol.core.methods.response.TransactionReceipt

class DepositTransferStatusSourceTest {

    private val blockApi = mock(DepositBlockApi::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val rpcCalls = mock(RpcCalls::class.java)

    private val sources = mock(AssetSourceRegistry::class.java)

    private val history = mock(AssetHistory::class.java)

    private val walletRepository = mock(WalletRepository::class.java)

    private val api = mock(Web3Api::class.java)

    private val blockSource = SwapTransactionBlockSource(blockApi = blockApi, rpcCalls = rpcCalls)

    private val subject = DepositTransferStatusSource(
        blockSource = blockSource,
        chainRegistry = chainRegistry,
        assetSourceRegistry = sources,
        walletRepository = walletRepository,
    )

    private val chain = mock(Chain::class.java)

    private val asset = mock(Chain.Asset::class.java)

    private val order = mock(ExternalSwapExecution::class.java)

    private val sender = ByteArray(32) { 1 }

    private val deposit = ByteArray(32) { 2 }

    private val amount = 230.toBigInteger()

    private val payer = "0x" + "ab".repeat(20)

    private val destination = "0x" + "cd".repeat(20)

    private val contract = "0x" + "ef".repeat(20)

    private val signedHash = "0x" + "11".repeat(32)

    private val block = "0x" + "22".repeat(32)

    private val included = EvmTransferOutcome.Included(successful = true, fee = BigInteger.TEN, blockHash = block, blockNumber = BigInteger.ONE)

    @Test
    fun `missing index entry makes no claim about the deposit`() = runTest {
        stubOrder()
        index()
        assertNull(subject.findStatus(order, "hash"))
        verifyNoInteractions(rpcCalls, history)
    }

    @Test
    fun `a block above the finalized head cannot settle the deposit`() = runTest {
        stubOrder()
        index(101)
        assertNull(subject.findStatus(order, "hash"))
        verifyNoInteractions(history)
    }

    @Test
    fun `only the reviewed transfer in the canonical block settles the deposit`() = runTest {
        stubOrder()
        index(98)
        `when`(rpcCalls.getBlockHash("chain", 98.toBigInteger())).thenReturn("canonical")
        val otherAsset = mock(Chain.Asset::class.java)
        `when`(otherAsset.chainId).thenReturn("other-chain")
        val unrelated = listOf(
            update(hash = "other"),
            update(from = deposit),
            update(to = sender),
            update(value = amount + 1.toBigInteger()),
            update(token = otherAsset),
        )
        `when`(history.fetchOperationsForBalanceChange(chain, asset, "canonical", sender)).thenReturn(unrelated, unrelated + update())
        assertNull(subject.findStatus(order, "hash"))
        assertEquals(Operation.Status.COMPLETED, subject.findStatus(order, "hash"))
    }

    @Test
    fun `a revert rejects the deposit only in a finalized canonical block`() = runTest {
        stubEvmOrder(Chain.Asset.Type.EvmErc20(contractAddress = contract))
        `when`(order.depositState).thenReturn(ExternalSwapExecution.DepositState.Submitted)
        `when`(walletRepository.resolvedEvmSubmission("chain", signedHash)).thenReturn(null)
        assertNull(subject.findStatus(order, signedHash))
        verifyNoInteractions(api)

        `when`(walletRepository.resolvedEvmSubmission("chain", signedHash)).thenReturn(included.copy(successful = false))
        val receipt = revertedReceipt()
        stubReceipt(receipt)
        stubFinalizedBlock("0x63")
        assertNull(subject.findStatus(order, signedHash))
        stubFinalizedBlock("0x64")
        assertEquals(Operation.Status.FAILED, subject.findStatus(order, signedHash))

        receipt.status = "0x1"
        assertNull(subject.findStatus(order, signedHash))
        stubReceipt(null)
        assertNull(subject.findStatus(order, signedHash))
        verifyNoInteractions(blockApi, rpcCalls, history)
    }

    @Test
    fun `a replaced nonce rejects the deposit only after its replacement is final`() = runTest {
        stubEvmOrder(Chain.Asset.Type.EvmNative)
        `when`(walletRepository.resolvedEvmSubmission("chain", signedHash)).thenReturn(EvmTransferOutcome.Dropped)
        stubReceipt(null)
        stubFinalizedNonce("0x5")
        assertNull(subject.findStatus(order, signedHash))

        `when`(walletRepository.resolvedEvmNonce("chain", signedHash)).thenReturn(4.toBigInteger())
        stubFinalizedNonce("0x4")
        assertNull(subject.findStatus(order, signedHash))
        stubFinalizedNonce("0x5")
        stubReceipt(revertedReceipt())
        assertNull(subject.findStatus(order, signedHash))
        stubReceipt(null)
        assertEquals(Operation.Status.FAILED, subject.findStatus(order, signedHash))
    }

    @Test
    fun `an unavailable node cannot reject the deposit`() = runTest {
        stubEvmOrder(Chain.Asset.Type.EvmNative)
        `when`(walletRepository.resolvedEvmSubmission("chain", signedHash)).thenReturn(EvmTransferOutcome.Dropped, included.copy(successful = false))
        `when`(chainRegistry.getEthereumApi("chain", ConnectionType.HTTPS)).thenReturn(null)
        repeat(2) { assertNull(subject.findStatus(order, signedHash)) }
    }

    private fun revertedReceipt() = TransactionReceipt().apply {
        transactionHash = signedHash
        blockHash = block
        status = "0x0"
        setBlockNumber("0x64")
    }

    private fun stubReceipt(receipt: TransactionReceipt?) {
        val response = EthGetTransactionReceipt().apply { result = receipt }
        doReturn(request(CompletableFuture.completedFuture(response))).`when`(api).ethGetTransactionReceipt(signedHash)
    }

    private fun stubFinalizedNonce(count: String) {
        val response = EthGetTransactionCount().apply { result = count }
        doReturn(request(CompletableFuture.completedFuture(response))).`when`(api).ethGetTransactionCount(payer, DefaultBlockParameterName.FINALIZED)
    }

    private fun stubFinalizedBlock(height: String) {
        val response = EthBlock().apply { result = EthBlock.Block().apply { setNumber(height) } }
        doReturn(request(CompletableFuture.completedFuture(response))).`when`(api).ethGetBlockByNumber(DefaultBlockParameterName.FINALIZED, false)
    }

    @Test
    fun `native deposit reconciliation verifies the exact signed transfer in the tracked block`() = runTest {
        stubEvmOrder(Chain.Asset.Type.EvmNative)
        val tx = Transaction().apply {
            hash = signedHash
            blockHash = block
            from = payer
            to = destination
            input = "0x"
            setValue("0xe6")
        }
        val response = EthTransaction().apply { result = tx }
        doReturn(request(CompletableFuture.completedFuture(response))).`when`(api).ethGetTransactionByHash(signedHash)

        assertEquals(Operation.Status.COMPLETED, subject.findStatus(order, signedHash))
        tx.setValue("0xe5")
        assertNull(subject.findStatus(order, signedHash))
        tx.setValue("0xe6")
        tx.to = payer
        assertNull(subject.findStatus(order, signedHash))
        tx.to = destination
        tx.blockHash = signedHash
        assertNull(subject.findStatus(order, signedHash))
        tx.blockHash = block
        tx.hash = block
        assertNull(subject.findStatus(order, signedHash))
        verifyNoInteractions(blockApi, rpcCalls, history)
    }

    @Test
    fun `successful token receipt requires a matching Transfer event from the reviewed contract`() = runTest {
        stubEvmOrder(Chain.Asset.Type.EvmErc20(contractAddress = contract))
        val receipt = TransactionReceipt().apply {
            transactionHash = signedHash
            blockHash = block
            from = payer
            to = contract
            status = "0x1"
            logs = emptyList()
        }
        val response = EthGetTransactionReceipt().apply { result = receipt }
        doReturn(request(CompletableFuture.completedFuture(response))).`when`(api).ethGetTransactionReceipt(signedHash)

        assertNull(subject.findStatus(order, signedHash))
        val unrelated = listOf(
            transferLog().apply { address = payer },
            transferLog().apply { transactionHash = block },
            transferLog().apply { isRemoved = true },
            transferLog().apply { topics = topics.take(2) },
            transferLog().apply { topics = listOf(topics[0], topics[2], topics[1]) },
            transferLog().apply { data = "0x" + "0".repeat(64) },
        )
        receipt.logs = unrelated
        assertNull(subject.findStatus(order, signedHash))
        receipt.logs = unrelated + transferLog()
        assertEquals(Operation.Status.COMPLETED, subject.findStatus(order, signedHash))
        receipt.status = null
        assertNull(subject.findStatus(order, signedHash))
        verifyNoInteractions(blockApi, rpcCalls, history)
    }

    @Test
    fun `successful submission and changed review terms never trigger extra network reads`() = runTest {
        stubEvmOrder(Chain.Asset.Type.EvmNative)
        `when`(order.depositState).thenReturn(ExternalSwapExecution.DepositState.Submitted)
        assertNull(subject.findStatus(order, signedHash))
        `when`(order.depositState).thenReturn(ExternalSwapExecution.DepositState.SubmissionUnknown)
        assertNull(subject.findStatus(order, block))
        `when`(order.payAmount).thenReturn("2.301".toBigDecimal())
        assertNull(subject.findStatus(order, signedHash))
        `when`(order.payAmount).thenReturn("2.30".toBigDecimal())
        `when`(order.signingAddress).thenReturn(destination)
        assertNull(subject.findStatus(order, signedHash))
        verifyNoInteractions(api, blockApi, rpcCalls, history)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `EVM proof read is bounded and cancellation propagates`() = runTest {
        stubEvmOrder(Chain.Asset.Type.EvmNative)
        val pending = CompletableFuture<EthTransaction>()
        doReturn(request(pending)).`when`(api).ethGetTransactionByHash(signedHash)
        assertNull(subject.findStatus(order, signedHash))
        assertEquals(5000L, testScheduler.currentTime)

        val cancelled = CancellationException()
        `when`(walletRepository.resolvedEvmSubmission("chain", signedHash)).thenThrow(cancelled)
        assertSame(cancelled, runCatching { subject.findStatus(order, signedHash) }.exceptionOrNull())
    }

    private fun transferLog() = Log().apply {
        transactionHash = signedHash
        blockHash = block
        address = contract
        topics = listOf(Erc20Queries.transferEventSignature(), "0x" + "00".repeat(12) + "ab".repeat(20), "0x" + "00".repeat(12) + "cd".repeat(20))
        data = "0x" + "00".repeat(31) + "e6"
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Response<*>> request(response: CompletableFuture<T>): Request<*, T> {
        val request = mock(Request::class.java) as Request<*, T>
        `when`(request.sendAsync()).thenReturn(response)
        return request
    }

    private suspend fun stubEvmOrder(type: Chain.Asset.Type) {
        stubOrder()
        `when`(asset.type).thenReturn(type)
        `when`(chain.isEthereumBased).thenReturn(true)
        `when`(order.refundAddress).thenReturn(payer)
        `when`(order.signingAddress).thenReturn("0x" + "AB".repeat(20))
        `when`(order.depositAddress).thenReturn(destination)
        `when`(order.signedHash).thenReturn(signedHash)
        `when`(order.depositState).thenReturn(ExternalSwapExecution.DepositState.SubmissionUnknown)
        `when`(walletRepository.resolvedEvmSubmission("chain", signedHash)).thenReturn(included)
        `when`(chainRegistry.getEthereumApi("chain", ConnectionType.HTTPS)).thenReturn(api)
    }

    private fun update(
        hash: String = "hash",
        from: ByteArray = sender,
        to: ByteArray = deposit,
        value: java.math.BigInteger = amount,
        token: Chain.Asset = asset,
    ) = RealtimeHistoryUpdate(hash, Operation.Status.COMPLETED, RealtimeHistoryUpdate.Type.Transfer(from, to, value, token))

    private suspend fun index(vararg heights: Int) {
        val result = DepositBlockApi.Result(SubQueryNodes(heights.map(DepositBlockApi::Block)))
        `when`(blockApi.find(eq("indexer"), any())).thenReturn(SubQueryResponse(result))
    }

    private suspend fun stubOrder() {
        `when`(chain.id).thenReturn("chain")
        `when`(chain.addressPrefix).thenReturn(42)
        `when`(chain.externalApis).thenReturn(listOf(Chain.ExternalApi.Transfers.Substrate("indexer")))
        `when`(chain.assetsById).thenReturn(mapOf(1 to asset))
        `when`(asset.chainId).thenReturn("chain")
        `when`(asset.id).thenReturn(1)
        `when`(asset.precision).thenReturn(Precision(2))
        val payerAddress = chain.addressOf(sender)
        val depositAddress = chain.addressOf(deposit)
        `when`(order.refundAddress).thenReturn(payerAddress)
        `when`(order.depositAddress).thenReturn(depositAddress)
        `when`(order.payAsset).thenReturn(FullChainAssetId("chain", 1))
        `when`(order.payAmount).thenReturn("2.30".toBigDecimal())
        `when`(chainRegistry.getChain("chain")).thenReturn(chain)
        val source = mock(AssetSource::class.java)
        `when`(sources.sourceFor(asset)).thenReturn(source)
        `when`(source.history).thenReturn(history)
        `when`(rpcCalls.getFinalizedHead("chain")).thenReturn("finalized")
        `when`(rpcCalls.getBlockHeader("chain", "finalized")).thenReturn(Header("0x64", null))
    }
}
