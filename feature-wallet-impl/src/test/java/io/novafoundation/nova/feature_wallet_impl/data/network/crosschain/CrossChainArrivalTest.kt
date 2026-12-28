package io.novafoundation.nova.feature_wallet_impl.data.network.crosschain

import io.novafoundation.nova.common.address.intoKey
import io.novafoundation.nova.common.data.network.runtime.model.SignedBlock
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.events.AssetEventDetector
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.events.model.DepositEvent
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransferBase
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainTransferArrival
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainTransferTracking
import io.novafoundation.nova.feature_wallet_impl.data.network.crosschain.dynamic.DynamicCrossChainTransactor
import io.novafoundation.nova.feature_wallet_impl.data.network.crosschain.legacy.LegacyCrossChainTransactor
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.BlockEvents
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.EventsRepository
import io.novafoundation.nova.runtime.network.rpc.RpcCalls
import io.novafoundation.nova.runtime.repository.ChainStateRepository
import io.novafoundation.nova.test_shared.whenever
import io.novasama.substrate_sdk_android.extensions.toHexString
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.GenericEvent
import io.novasama.substrate_sdk_android.runtime.metadata.module.Event
import io.novasama.substrate_sdk_android.runtime.metadata.module.Module
import java.math.BigInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions

class CrossChainArrivalTest {

    private val assetSourceRegistry = mock(AssetSourceRegistry::class.java)

    private val eventsRepository = mock(EventsRepository::class.java)

    private val chainStateRepository = mock(ChainStateRepository::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val dynamic = mock(DynamicCrossChainTransactor::class.java)

    private val legacy = mock(LegacyCrossChainTransactor::class.java)

    private val rpcCalls = mock(RpcCalls::class.java)

    private val transactor = RealCrossChainTransactor(
        assetSourceRegistry = assetSourceRegistry,
        eventsRepository = eventsRepository,
        chainStateRepository = chainStateRepository,
        chainRegistry = chainRegistry,
        dynamic = dynamic,
        legacy = legacy,
        rpcCalls = rpcCalls,
    )

    private val transfer = mock(AssetTransferBase::class.java)

    private val destination = mock(Chain::class.java)

    private val destinationAsset = mock(Chain.Asset::class.java)

    private val detector = mock(AssetEventDetector::class.java)

    private val recipient = ByteArray(32) { 7 }.intoKey()

    private val id = ByteArray(32) { 3 }

    private val tracking = CrossChainTransferTracking(destinationChainId = "destination", nextBlock = BigInteger.TEN, messageId = id.toHexString())

    @Before
    fun setup(): Unit = runBlocking {
        whenever(destination.id).thenReturn("destination")
        whenever(transfer.destinationChain).thenReturn(destination)
        whenever(transfer.destinationChainAsset).thenReturn(destinationAsset)
        whenever(transfer.recipientAccountId).thenReturn(recipient)
        whenever(transfer.amountPlanks).thenReturn(BigInteger.valueOf(100))
        whenever(rpcCalls.getFinalizedHead("destination")).thenReturn("finalized")
        whenever(rpcCalls.getBlockHeader("destination", "finalized")).thenReturn(SignedBlock.Block.Header(numberRaw = "0xa", parentHash = null))
        whenever(rpcCalls.getBlockHash("destination", BigInteger.TEN)).thenReturn("block10")
        whenever(assetSourceRegistry.getEventDetector(destinationAsset)).thenReturn(detector)
    }

    @Test
    fun `unfinalized destination blocks are not read`() = runBlocking {
        val result = transactor.findArrival(transfer, tracking.copy(nextBlock = BigInteger.valueOf(11)))
        assertNull(result)
        verifyNoInteractions(eventsRepository)
    }

    @Test
    fun `same beneficiary deposit from a different message cannot advance the swap`() = runBlocking {
        val deposit = event("Balances", "Deposit", emptyList())
        val processed = event("MessageQueue", "Processed", listOf(ByteArray(32) { 4 }, null, null, true))
        whenever(eventsRepository.getBlockEvents("destination", "block10")).thenReturn(block(listOf(deposit, processed)))
        whenever(detector.detectDeposit(deposit)).thenReturn(DepositEvent(destination = recipient, amount = BigInteger.TEN))
        val cursors = mutableListOf<CrossChainTransferTracking>()
        assertNull(transactor.findArrival(transfer, tracking, cursors::add))
        assertEquals(BigInteger.valueOf(11), cursors.single().nextBlock)
    }

    @Test
    fun `matching finalized message supplies its actual amount and destination block`() = runBlocking {
        val deposit = event("Balances", "Deposit", emptyList())
        val processed = event("MessageQueue", "Processed", listOf(id, null, null, true))
        whenever(eventsRepository.getBlockEvents("destination", "block10")).thenReturn(block(listOf(deposit, processed)))
        whenever(detector.detectDeposit(deposit)).thenReturn(DepositEvent(destination = recipient, amount = BigInteger.valueOf(94)))
        val arrival = transactor.findArrival(transfer, tracking)
        assertEquals(CrossChainTransferArrival.Received(amount = BigInteger.valueOf(94), blockHash = "block10"), arrival)
    }

    @Test
    fun `a finalized failed message is terminal even if it emitted a deposit`() = runBlocking {
        val deposit = event("Balances", "Deposit", emptyList())
        val failed = event("MessageQueue", "Processed", listOf(id, null, null, false))
        whenever(eventsRepository.getBlockEvents("destination", "block10")).thenReturn(block(listOf(deposit, failed)))

        assertEquals(CrossChainTransferArrival.Failed(blockHash = "block10"), transactor.findArrival(transfer, tracking))
        verifyNoInteractions(detector)
    }

    @Test
    fun `ambiguous same beneficiary deposits cannot be summed into spendable output`() = runBlocking {
        val deposit = event("Balances", "Deposit", emptyList())
        val processed = event("MessageQueue", "Processed", listOf(id, null, null, true))
        whenever(eventsRepository.getBlockEvents("destination", "block10")).thenReturn(block(listOf(deposit, deposit, processed)))
        whenever(detector.detectDeposit(deposit)).thenReturn(DepositEvent(destination = recipient, amount = BigInteger.TEN))
        val result = runCatching { transactor.findArrival(transfer, tracking) }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
    }

    private fun block(events: List<GenericEvent.Instance>) = BlockEvents(initialization = events, applyExtrinsic = emptyList(), finalization = emptyList())

    private fun event(moduleName: String, name: String, arguments: List<Any?>): GenericEvent.Instance {
        val module = mock(Module::class.java)
        whenever(module.name).thenReturn(moduleName)
        val event = Event(name = name, index = 0 to 0, arguments = emptyList(), documentation = emptyList())
        return GenericEvent.Instance(module = module, event = event, arguments = arguments)
    }
}
