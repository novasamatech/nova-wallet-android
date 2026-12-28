package io.novafoundation.nova.feature_wallet_impl.data.network.blockchain.assets.history.utility

import android.util.Log
import io.novafoundation.nova.common.utils.Modules
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.realtime.substrate.assetConversionSwapAmounts
import io.novafoundation.nova.common.data.network.runtime.binding.MultiAddress
import io.novafoundation.nova.common.data.network.runtime.binding.bindMultiAddress
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.realtime.RealtimeHistoryUpdate
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.realtime.substrate.SubstrateRealtimeOperationFetcher
import io.novafoundation.nova.feature_wallet_api.data.repository.CoinPriceRepository
import io.novafoundation.nova.feature_wallet_impl.data.network.subquery.SubQueryOperationsApi
import io.novafoundation.nova.feature_wallet_impl.data.storage.TransferCursorStorage
import io.novafoundation.nova.runtime.di.RuntimeModule
import io.novafoundation.nova.runtime.extrinsic.visitor.extrinsic.api.walkToList
import io.novafoundation.nova.runtime.extrinsic.visitor.extrinsic.api.ExtrinsicVisit
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.runtime.RuntimeProvider
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.ExtrinsicWithEvents
import io.novasama.substrate_sdk_android.runtime.RuntimeSnapshot
import io.novasama.substrate_sdk_android.runtime.definitions.types.composite.DictEnum
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.Extrinsic
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.GenericCall
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.GenericEvent
import io.novasama.substrate_sdk_android.runtime.metadata.RuntimeMetadata
import io.novasama.substrate_sdk_android.runtime.metadata.module.Event
import io.novasama.substrate_sdk_android.runtime.metadata.module.MetadataFunction
import io.novasama.substrate_sdk_android.runtime.metadata.module.Module
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import io.novafoundation.nova.test_shared.whenever

class NativeAssetHistoryTest {

    private val chainRegistry = mock(ChainRegistry::class.java)
    private val metadata = mock(RuntimeMetadata::class.java)
    private val chain = mock(Chain::class.java)
    private val asset = mock(Chain.Asset::class.java)
    private val balances = mock(Module::class.java)
    private val origin = ByteArray(32) { 1 }
    private val recipient = ByteArray(32) { 2 }
    private val signedAmount = 100.toBigInteger()
    private val calls = listOf("transfer", "transfer_keep_alive", "transfer_allow_death", "transfer_all").associateWith { name ->
        MetadataFunction(name, emptyList(), emptyList(), 0 to 0)
    }

    private lateinit var history: NativeAssetHistory

    private lateinit var extractor: SubstrateRealtimeOperationFetcher.Extractor

    @Before
    fun setUp() = runBlocking {
        val runtimeProvider = mock(RuntimeProvider::class.java)
        val runtime = mock(RuntimeSnapshot::class.java)
        whenever(chain.id).thenReturn("hub")
        whenever(chain.swap).thenReturn(emptyList())
        whenever(chainRegistry.getRuntimeProvider("hub")).thenReturn(runtimeProvider)
        whenever(runtimeProvider.get()).thenReturn(runtime)
        whenever(runtime.metadata).thenReturn(metadata)
        whenever(metadata.modules).thenReturn(mapOf("Balances" to balances))
        whenever(balances.name).thenReturn("Balances")
        whenever(balances.calls).thenReturn(calls)

        val fetcherFactory = mock(SubstrateRealtimeOperationFetcher.Factory::class.java)
        val operationsApi = mock(SubQueryOperationsApi::class.java)
        val cursorStorage = mock(TransferCursorStorage::class.java)
        val priceRepository = mock(CoinPriceRepository::class.java)
        history = NativeAssetHistory(
            chainRegistry = chainRegistry,
            realtimeOperationFetcherFactory = fetcherFactory,
            walletOperationsApi = operationsApi,
            cursorStorage = cursorStorage,
            coinPriceRepository = priceRepository
        )
        val source = history.realtimeFetcherSources(chain).single() as SubstrateRealtimeOperationFetcher.Factory.Source.FromExtractor
        extractor = source.extractor
    }

    @Test
    fun `native input has an AssetConversion swap extractor when the chain supports it`() {
        whenever(chain.swap).thenReturn(listOf(Chain.Swap.ASSET_CONVERSION))

        val sources = history.realtimeFetcherSources(chain).filterIsInstance<SubstrateRealtimeOperationFetcher.Factory.Source.Known>()

        assertEquals(SubstrateRealtimeOperationFetcher.Factory.Source.Known.Id.ASSET_CONVERSION_SWAP, sources.single().id)
    }

    @Test
    fun `custom fee and refund exchanges are excluded from the actual swap amounts`() {
        fun swap(input: Int, output: Int) = event(
            Modules.ASSET_CONVERSION,
            "SwapExecuted",
            listOf(origin, recipient, input.toBigInteger(), output.toBigInteger())
        )

        val trade = swap(420, 77)
        val fee = swap(4, 2)
        val refund = swap(1, 2)
        val payment = event(Modules.ASSET_TX_PAYMENT, "AssetTxFeePaid", emptyList())
        val expected = 420.toBigInteger() to 77.toBigInteger()
        assertEquals(expected, listOf(trade).assetConversionSwapAmounts())
        assertEquals(expected, listOf(fee, trade, payment).assetConversionSwapAmounts())
        assertEquals(expected, listOf(fee, trade, refund, payment).assetConversionSwapAmounts())
        assertEquals(null, listOf(payment).assetConversionSwapAmounts())
    }

    @Test
    fun `trade is found when the runtime reports fee exchanges as credit swaps`() {
        val trade = event(Modules.ASSET_CONVERSION, "SwapExecuted", listOf(origin, recipient, 420.toBigInteger(), 77.toBigInteger()))
        val feeExchange = event(Modules.ASSET_CONVERSION, "SwapCreditExecuted", listOf(4.toBigInteger(), 2.toBigInteger(), emptyList<Any?>()))
        val payment = event(Modules.ASSET_TX_PAYMENT, "AssetTxFeePaid", emptyList())
        val expected = 420.toBigInteger() to 77.toBigInteger()

        assertEquals(expected, listOf(feeExchange, trade, payment).assetConversionSwapAmounts())
        assertEquals(expected, listOf(feeExchange, trade, feeExchange, payment).assetConversionSwapAmounts())
        assertEquals(null, listOf(feeExchange, payment).assetConversionSwapAmounts())
        assertEquals(null, listOf(feeExchange, trade, trade, payment).assetConversionSwapAmounts())
    }

    @Test
    fun `failed fixed amount transfer uses dispatch origin and signed call without a transfer event`() = runBlocking {
        for (name in listOf("transfer", "transfer_keep_alive", "transfer_allow_death")) {
            val transfer = extract(name, success = false) as RealtimeHistoryUpdate.Type.Transfer
            assertArrayEquals(origin, transfer.senderId)
            assertArrayEquals(recipient, transfer.recipientId)
            assertEquals(signedAmount, transfer.amountInPlanks)
            assertEquals(asset, transfer.chainAsset)
        }
    }

    @Test
    fun `proxy succeeds but its failed transfer belongs to the proxied account`() = runBlocking {
        val proxy = mock(Module::class.java)
        whenever(proxy.name).thenReturn("Proxy")
        val system = mock(Module::class.java)
        whenever(system.name).thenReturn("System")
        val proxyExecuted = Event("ProxyExecuted", 1 to 0, emptyList(), emptyList())
        whenever(proxy.events).thenReturn(mapOf("ProxyExecuted" to proxyExecuted))
        whenever(metadata.modules).thenReturn(mapOf("Balances" to balances, "Proxy" to proxy))
        val depositCall = GenericCall.Instance(balances, calls.getValue("transfer_keep_alive"), mapOf("dest" to recipient, "value" to signedAmount))
        val proxyCall = GenericCall.Instance(
            module = proxy,
            function = MetadataFunction("proxy", emptyList(), emptyList(), 1 to 0),
            arguments = mapOf("real" to bindMultiAddress(MultiAddress.Id(origin)), "call" to depositCall),
        )
        val signingAccount = ByteArray(32) { 3 }
        val signed = Extrinsic.ExtrinsicType.Signed(bindMultiAddress(MultiAddress.Id(signingAccount)), null, emptyMap())
        val events = listOf(
            GenericEvent.Instance(proxy, proxyExecuted, listOf(DictEnum.Entry("Err", null))),
            GenericEvent.Instance(system, Event("ExtrinsicSuccess", 2 to 0, emptyList(), emptyList()), emptyList()),
        )
        val root = ExtrinsicWithEvents(Extrinsic.Instance(signed, proxyCall), "deposit-hash", events)
        val walk = RuntimeModule().provideExtrinsicWalk(chainRegistry)
        mockStatic(Log::class.java).use {
            val depositVisit = walk.walkToList(root, chain.id).single { it.call === depositCall }
            assertEquals(false, depositVisit.success)
            val transfer = extractor.extractRealtimeHistoryUpdates(depositVisit, chain, asset) as RealtimeHistoryUpdate.Type.Transfer
            assertArrayEquals(origin, transfer.senderId)
            assertArrayEquals(recipient, transfer.recipientId)
            assertEquals(signedAmount, transfer.amountInPlanks)
        }
    }

    @Test
    fun `failed transfer all has no known amount`() = runBlocking {
        assertNull(extract("transfer_all", success = false, arguments = mapOf("dest" to recipient, "keep_alive" to true)))
    }

    @Test
    fun `successful transfer uses the amount in its transfer event`() = runBlocking {
        assertNull(extract("transfer_keep_alive", success = true))
        val event = mock(Event::class.java)
        whenever(event.name).thenReturn("Transfer")
        val transferredAmount = 80.toBigInteger()
        val transferEvent = GenericEvent.Instance(balances, event, listOf(origin, recipient, transferredAmount))
        val transfer = extract("transfer_keep_alive", success = true, events = listOf(transferEvent)) as RealtimeHistoryUpdate.Type.Transfer
        assertEquals(transferredAmount, transfer.amountInPlanks)
    }

    private fun event(pallet: String, name: String, arguments: List<Any?>): GenericEvent.Instance {
        val module = mock(Module::class.java)
        whenever(module.name).thenReturn(pallet)
        val event = Event(name = name, index = 0 to 0, arguments = emptyList(), documentation = emptyList())
        return GenericEvent.Instance(module = module, event = event, arguments = arguments)
    }

    private suspend fun extract(
        name: String,
        success: Boolean,
        arguments: Map<String, Any?> = mapOf("dest" to recipient, "value" to signedAmount),
        events: List<GenericEvent.Instance> = emptyList(),
    ): RealtimeHistoryUpdate.Type? {
        val call = GenericCall.Instance(balances, calls.getValue(name), arguments)
        val root = mock(ExtrinsicWithEvents::class.java)
        val visit = ExtrinsicVisit(root, call, success, events, origin)
        return extractor.extractRealtimeHistoryUpdates(visit, chain, asset)
    }
}
