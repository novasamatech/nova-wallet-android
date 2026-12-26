package io.novafoundation.nova.feature_swap_impl.data.fees

import io.novafoundation.nova.common.address.intoKey
import io.novafoundation.nova.feature_swap_impl.data.SwapTransactionBlockSource
import io.novafoundation.nova.feature_swap_impl.data.exchanger.DepositBlockApi
import io.novafoundation.nova.common.data.network.runtime.model.SignedBlock
import io.novafoundation.nova.common.utils.Precision
import io.novafoundation.nova.common.utils.structOf
import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.core_db.model.SwapExchangeTypeLocal
import io.novafoundation.nova.core_db.model.SwapRouteEdgeLocal
import io.novafoundation.nova.core_db.model.SwapStepExecutionLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.events.AssetEventDetector
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.events.model.DepositEvent
import io.novafoundation.nova.feature_xcm_api.asset.MultiAsset
import io.novafoundation.nova.feature_xcm_api.asset.MultiAssets
import io.novafoundation.nova.feature_xcm_api.converter.MultiLocationConverter
import io.novafoundation.nova.feature_xcm_api.converter.MultiLocationConverterFactory
import io.novafoundation.nova.feature_xcm_api.multiLocation.MultiLocation
import io.novafoundation.nova.feature_xcm_api.multiLocation.RelativeMultiLocation
import io.novafoundation.nova.feature_xcm_api.multiLocation.toMultiLocation
import io.novafoundation.nova.feature_xcm_api.versions.XcmVersion
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.BlockEvents
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.EventsRepository
import io.novafoundation.nova.runtime.network.rpc.RpcCalls
import io.novafoundation.nova.test_shared.whenever
import io.novasama.substrate_sdk_android.extensions.toHexString
import io.novasama.substrate_sdk_android.runtime.definitions.types.composite.DictEnum
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.GenericEvent
import io.novasama.substrate_sdk_android.runtime.metadata.module.Event
import io.novasama.substrate_sdk_android.runtime.metadata.module.Module
import java.math.BigInteger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock

class SwapCrossChainFeeSourceTest {

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val eventsRepository = mock(EventsRepository::class.java)

    private val rpcCalls = mock(RpcCalls::class.java)

    private val assetSourceRegistry = mock(AssetSourceRegistry::class.java)

    private val converterFactory = mock(MultiLocationConverterFactory::class.java)

    private val converter = mock(MultiLocationConverter::class.java)

    private val detector = mock(AssetEventDetector::class.java)

    private val originChain = mock(Chain::class.java)

    private val destinationChain = mock(Chain::class.java)

    private val originAsset = mock(Chain.Asset::class.java)

    private val destinationAsset = mock(Chain.Asset::class.java)

    private val blockApi = mock(DepositBlockApi::class.java)

    private val blockSource = SwapTransactionBlockSource(blockApi = blockApi, rpcCalls = rpcCalls)

    private val source = SwapCrossChainFeeSource(
        chainRegistry = chainRegistry,
        eventsRepository = eventsRepository,
        blockSource = blockSource,
        assetSourceRegistry = assetSourceRegistry,
        multiLocationConverterFactory = converterFactory,
    )

    private val sender = ByteArray(32) { 1 }.intoKey()

    private val assetLocation = RelativeMultiLocation(parents = 0, interior = MultiLocation.Interior.Here)

    private val messageId = ByteArray(32) { 3 }

    private val depositEvent = event(module = "Balances", name = "Deposit")

    @Test
    fun `direct finalized message proves the difference from actual holding to its single deposit`() = runTest {
        stubDestination()
        assertEquals(BigInteger.TEN, source.paidFromAmount(step(), listOf(sent())))
    }

    @Test
    fun `known zero requires matching initial holding and actual deposit`() = runTest {
        stubDestination(received = 1000)
        val step = step().let { it.copy(execution = it.execution!!.copy(receivedAmountInPlanks = "1000")) }
        assertEquals(BigInteger.ZERO, source.paidFromAmount(step, listOf(sent())))
    }

    @Test
    fun `origin holding deduction cannot be omitted from the total`() = runTest {
        assertNull(source.paidFromAmount(step(), listOf(sent(amount = 995))))
    }

    @Test
    fun `remote forwarding and origin trapped assets keep the estimate`() = runTest {
        assertNull(source.paidFromAmount(step(), listOf(sent(extra = listOf(DictEnum.Entry("DepositReserveAsset", null))))))
        assertNull(source.paidFromAmount(step(), listOf(sent(), event("PolkadotXcm", "AssetsTrapped"))))
    }

    @Test
    fun `neighbor message cannot supply the deposit`() = runTest {
        stubDestination(id = ByteArray(32) { 9 })
        assertNull(source.paidFromAmount(step(), listOf(sent())))
    }

    @Test
    fun `a separate fee deposit in the same message does not hide the beneficiary credit`() = runTest {
        val feeDeposit = event(module = "Balances", name = "Deposit")
        val feeAccount = ByteArray(32) { 2 }.intoKey()
        stubDestination(extra = listOf(feeDeposit))
        whenever(detector.detectDeposit(feeDeposit)).thenReturn(DepositEvent(destination = feeAccount, amount = BigInteger.TEN))

        assertEquals(BigInteger.TEN, source.paidFromAmount(step(), listOf(sent())))
    }

    @Test
    fun `a matching amount credited only to another account cannot prove the fee`() = runTest {
        val otherAccount = ByteArray(32) { 2 }.intoKey()
        stubDestination()
        whenever(detector.detectDeposit(depositEvent)).thenReturn(DepositEvent(destination = otherAccount, amount = 990.toBigInteger()))

        assertNull(source.paidFromAmount(step(), listOf(sent())))
    }

    @Test
    fun `destination trapped assets and multiple deposits to the beneficiary prevent claiming an exact fee`() = runTest {
        stubDestination(extra = listOf(event("PolkadotXcm", "AssetsTrapped")))
        assertNull(source.paidFromAmount(step(), listOf(sent())))
        stubDestination(extra = listOf(depositEvent))
        assertNull(source.paidFromAmount(step(), listOf(sent())))
    }

    @Test
    fun `reorganized or unfinalized destination evidence cannot be used`() = runTest {
        stubDestination()
        whenever(rpcCalls.getBlockHash("destination", BigInteger.TEN)).thenReturn("replacement")
        assertNull(source.paidFromAmount(step(), listOf(sent())))
        whenever(rpcCalls.getBlockHeader("destination", "finalized")).thenReturn(header("0x9"))
        assertNull(source.paidFromAmount(step(), listOf(sent())))
    }

    @Test
    fun `different precision or mismatching saved receive keep the estimate`() = runTest {
        stubDestination(received = 989)
        assertNull(source.paidFromAmount(step(), listOf(sent())))
        whenever(originAsset.precision).thenReturn(Precision(12))
        assertNull(source.paidFromAmount(step(), listOf(sent())))
    }

    @Test
    fun `missing receipt and incomplete transfer keep the estimate`() = runTest {
        assertNull(source.paidFromAmount(step(), emptyList()))
        val step = step().let { it.copy(execution = it.execution!!.copy(state = SwapStepExecutionLocal.State.ORIGIN_EXECUTED)) }
        assertNull(source.paidFromAmount(step, listOf(sent())))
    }

    @Test
    fun `saved actual spent cannot contradict initial holding`() = runTest {
        val step = step().let { it.copy(execution = it.execution!!.copy(actualSpentAmountInPlanks = "1005")) }
        assertNull(source.paidFromAmount(step, listOf(sent())))
    }

    @Test
    fun `delivery resolves the actual paid asset and payer`() = runTest {
        stubPayment()
        assertEquals(BigInteger.TEN, source.paidByAccount(step(), originAsset, listOf(payment())))
        assertNull(source.paidByAccount(step(), originAsset, listOf(payment(payer = ByteArray(32) { 2 }.intoKey().toMultiLocation()))))
        assertNull(source.paidByAccount(step(), originAsset, listOf(payment(payer = assetLocation))))
        assertNull(source.paidByAccount(step(), originAsset, emptyList()))
        assertNull(source.paidByAccount(step(), originAsset, listOf(payment(), payment())))
    }

    @Test
    fun `delivery paid in another asset cannot become the expected asset fee`() = runTest {
        stubPayment()
        whenever(converter.toChainAsset(assetLocation)).thenReturn(destinationAsset)
        whenever(destinationAsset.chainId).thenReturn("destination")
        whenever(destinationAsset.id).thenReturn(2)
        assertNull(source.paidByAccount(step(), originAsset, listOf(payment())))
    }

    private suspend fun stubDestination(
        received: Int = 990,
        id: ByteArray = messageId,
        extra: List<GenericEvent.Instance> = emptyList(),
    ) {
        whenever(chainRegistry.getChain("origin")).thenReturn(originChain)
        whenever(chainRegistry.getChain("destination")).thenReturn(destinationChain)
        whenever(originChain.assetsById).thenReturn(mapOf(1 to originAsset))
        whenever(destinationChain.id).thenReturn("destination")
        whenever(destinationAsset.chainId).thenReturn("destination")
        whenever(destinationAsset.id).thenReturn(2)
        whenever(originAsset.precision).thenReturn(Precision(10))
        whenever(destinationAsset.precision).thenReturn(Precision(10))
        whenever(converterFactory.defaultSync(destinationChain)).thenReturn(converter)
        whenever(converter.toChainAsset(assetLocation)).thenReturn(destinationAsset)
        whenever(rpcCalls.getFinalizedHead("destination")).thenReturn("finalized")
        whenever(rpcCalls.getBlockHeader("destination", "block")).thenReturn(header("0xa"))
        whenever(rpcCalls.getBlockHeader("destination", "finalized")).thenReturn(header("0xb"))
        whenever(rpcCalls.getBlockHash("destination", BigInteger.TEN)).thenReturn("block")
        val events = listOf(depositEvent) + extra + event("MessageQueue", "Processed", listOf(id, null, true))
        val block = BlockEvents(initialization = events, applyExtrinsic = emptyList(), finalization = emptyList())
        whenever(eventsRepository.getBlockEvents("destination", "block")).thenReturn(block)
        whenever(assetSourceRegistry.getEventDetector(destinationAsset)).thenReturn(detector)
        whenever(detector.detectDeposit(depositEvent)).thenReturn(DepositEvent(destination = sender, amount = received.toBigInteger()))
    }

    private suspend fun stubPayment() {
        whenever(chainRegistry.getChain("origin")).thenReturn(originChain)
        whenever(originAsset.chainId).thenReturn("origin")
        whenever(originAsset.id).thenReturn(1)
        whenever(converterFactory.defaultSync(originChain)).thenReturn(converter)
        whenever(converter.toChainAsset(assetLocation)).thenReturn(originAsset)
    }

    private fun sent(amount: Int = 1000, extra: List<DictEnum.Entry<*>> = emptyList()): GenericEvent.Instance {
        val message = listOf(
            DictEnum.Entry("WithdrawAsset", assets(amount)),
            DictEnum.Entry(
                "BuyExecution",
                structOf(
                    "fees" to MultiAsset.from(assetLocation, amount.toBigInteger()).toEncodableInstance(XcmVersion.V4),
                    "weightLimit" to DictEnum.Entry("Unlimited", null),
                ),
            ),
            DictEnum.Entry(
                "DepositAsset",
                structOf(
                    "assets" to DictEnum.Entry("Wild", DictEnum.Entry("AllCounted", BigInteger.ONE)),
                    "beneficiary" to sender.toMultiLocation().toEncodableInstance(XcmVersion.V4),
                ),
            ),
        ) + extra
        return event("PolkadotXcm", "Sent", listOf(null, null, message, messageId))
    }

    private fun payment(payer: RelativeMultiLocation = sender.toMultiLocation()) =
        event("PolkadotXcm", "FeesPaid", listOf(payer.toEncodableInstance(XcmVersion.V4), assets(10)))

    private fun assets(amount: Int) = MultiAssets(MultiAsset.from(assetLocation, amount.toBigInteger())).toEncodableInstance(XcmVersion.V4)

    private fun header(number: String) = SignedBlock.Block.Header(numberRaw = number, parentHash = null)

    private fun step() = SwapStepLocal(
        swapId = "swap",
        id = "0",
        position = 0,
        type = SwapStepLocal.Type.ON_CHAIN,
        route = listOf(
            SwapRouteEdgeLocal(
                exchangeType = SwapExchangeTypeLocal.CROSS_CHAIN,
                assetIn = AssetAndChainId(chainId = "origin", assetId = 1),
                assetOut = AssetAndChainId(chainId = "destination", assetId = 2),
                poolId = null,
            )
        ),
        execution = SwapStepExecutionLocal(
            sessionId = "session",
            confirmedFees = emptyList(),
            chainId = "origin",
            createdAt = 0,
            state = SwapStepExecutionLocal.State.COMPLETED,
            amountInPlanks = "1000",
            estimatedAmountOutPlanks = "990",
            limitInPlanks = "980",
            specifiedIn = true,
            signedHash = "signed",
            blockHash = "origin-block",
            receivedAmountInPlanks = "990",
            executingAccount = sender.value.toHexString(),
            signingAccount = sender.value.toHexString(),
            executionType = SwapStepExecutionLocal.ExecutionType.IMMEDIATE,
            destinationChainId = "destination",
            destinationBlockHash = "block",
            messageId = messageId.toHexString(),
        ),
    )

    private fun event(module: String, name: String, arguments: List<Any?> = emptyList()): GenericEvent.Instance {
        val metadataModule = mock(Module::class.java)
        whenever(metadataModule.name).thenReturn(module)
        val metadataEvent = Event(name = name, index = 0 to 0, documentation = emptyList(), arguments = emptyList())
        return GenericEvent.Instance(module = metadataModule, event = metadataEvent, arguments = arguments)
    }
}
