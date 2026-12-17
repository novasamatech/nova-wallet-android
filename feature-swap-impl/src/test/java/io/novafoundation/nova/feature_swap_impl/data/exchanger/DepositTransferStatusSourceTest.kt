package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.common.data.network.runtime.model.SignedBlock.Block.Header
import io.novafoundation.nova.common.data.network.subquery.SubQueryNodes
import io.novafoundation.nova.common.data.network.subquery.SubQueryResponse
import io.novafoundation.nova.common.utils.Precision
import io.novafoundation.nova.feature_swap_impl.data.SwapTransactionBlockSource
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSource
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.AssetHistory
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.realtime.RealtimeHistoryUpdate
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.runtime.network.rpc.RpcCalls
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.eq
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

class DepositTransferStatusSourceTest {

    private val blockApi = mock(DepositBlockApi::class.java)
    private val chainRegistry = mock(ChainRegistry::class.java)
    private val rpcCalls = mock(RpcCalls::class.java)
    private val sources = mock(AssetSourceRegistry::class.java)
    private val history = mock(AssetHistory::class.java)

    private val blockSource = SwapTransactionBlockSource(blockApi = blockApi, rpcCalls = rpcCalls)

    private val subject = DepositTransferStatusSource(blockSource = blockSource, chainRegistry = chainRegistry, assetSourceRegistry = sources)

    private val chain = mock(Chain::class.java)
    private val asset = mock(Chain.Asset::class.java)
    private val order = mock(ExternalSwapExecution::class.java)
    private val sender = ByteArray(32) { 1 }
    private val deposit = ByteArray(32) { 2 }
    private val amount = 230.toBigInteger()

    @Test
    fun `missing index entry makes no claim about the deposit`() = runTest {
        stubOrder()
        index()
        assertNull(subject.findFinalizedStatus(order, "hash"))
        verifyNoInteractions(rpcCalls, history)
    }

    @Test
    fun `a block above the finalized head cannot settle the deposit`() = runTest {
        stubOrder()
        index(101)
        assertNull(subject.findFinalizedStatus(order, "hash"))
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
        assertNull(subject.findFinalizedStatus(order, "hash"))
        assertEquals(Operation.Status.COMPLETED, subject.findFinalizedStatus(order, "hash"))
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
