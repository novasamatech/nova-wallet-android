package io.novafoundation.nova.feature_swap_impl.data

import android.util.Log
import io.novafoundation.nova.common.data.network.runtime.model.SignedBlock
import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.core_db.model.SwapExchangeTypeLocal
import io.novafoundation.nova.core_db.model.SwapFeeLocal
import io.novafoundation.nova.core_db.model.SwapRouteEdgeLocal
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSource
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.AssetHistory
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.realtime.RealtimeHistoryUpdate
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransferBase
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainTransferArrival
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainTransferTracking
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetWithAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.di.RuntimeModule
import io.novafoundation.nova.runtime.multiNetwork.runtime.RuntimeProvider
import io.novasama.substrate_sdk_android.runtime.RuntimeSnapshot
import io.novasama.substrate_sdk_android.runtime.definitions.types.composite.DictEnum
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.Extrinsic
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.GenericCall
import io.novasama.substrate_sdk_android.runtime.metadata.RuntimeMetadata
import io.novasama.substrate_sdk_android.runtime.metadata.module.MetadataFunction
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.ExtrinsicWithEvents
import io.novasama.substrate_sdk_android.extensions.toHexString
import io.novasama.substrate_sdk_android.runtime.AccountId
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.GenericEvent
import io.novasama.substrate_sdk_android.runtime.metadata.module.Event
import io.novasama.substrate_sdk_android.runtime.metadata.module.Module
import org.junit.Assert.assertEquals
import io.novafoundation.nova.core_db.model.SwapLocal
import io.novafoundation.nova.core_db.model.SwapStepExecutionLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.core_db.model.SwapWithDetails
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_swap_impl.data.exchanger.DepositBlockApi
import io.novafoundation.nova.feature_swap_impl.data.repository.SwapExecutionRepository
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapOnChainRecoveryInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapRecoveryOrigin
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapRecoveryStep
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.CrossChainTransfersUseCase
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.EventsRepository
import io.novafoundation.nova.runtime.network.rpc.RpcCalls
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.whenever
import java.math.BigInteger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.mockito.MockedStatic
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

class SwapExecutionRecoverySourceTest {

    private val executionRepository = mock(SwapExecutionRepository::class.java)

    private val blockApi = mock(DepositBlockApi::class.java)

    private val rpcCalls = mock(RpcCalls::class.java)

    private val eventsRepository = mock(EventsRepository::class.java)

    private val assetSourceRegistry = mock(AssetSourceRegistry::class.java)

    private val crossChainTransfersUseCase = mock(CrossChainTransfersUseCase::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val accountRepository = mock(AccountRepository::class.java)

    private val runtimeModule = RuntimeModule()

    private val extrinsicWalk = runtimeModule.provideExtrinsicWalk(chainRegistry)

    private val runtimeProvider = mock(RuntimeProvider::class.java)

    private val runtime = mock(RuntimeSnapshot::class.java)

    private val metadata = mock(RuntimeMetadata::class.java)

    private val blockSource = SwapTransactionBlockSource(blockApi = blockApi, rpcCalls = rpcCalls)

    private val recoverySource = SwapExecutionRecoverySource(
        blockSource = blockSource,
        eventsRepository = eventsRepository,
        assetSourceRegistry = assetSourceRegistry,
        chainRegistry = chainRegistry,
        extrinsicWalk = extrinsicWalk,
    )

    private val chain = mock(Chain::class.java)

    private val wallet = mock(MetaAccount::class.java)

    private val destination = mock(Chain::class.java)

    private val inputSource = mock(AssetSource::class.java)

    private val outputSource = mock(AssetSource::class.java)

    private val inputHistory = mock(AssetHistory::class.java)

    private val outputHistory = mock(AssetHistory::class.java)

    private val recoveryInteractor = SwapOnChainRecoveryInteractor(
        executionRepository = executionRepository,
        recoverySource = recoverySource,
        accountRepository = accountRepository,
        crossChainTransfersUseCase = crossChainTransfersUseCase,
        chainRegistry = chainRegistry,
    )

    private val sender = ByteArray(32) { 1 }

    private val otherAccount = ByteArray(32) { 2 }

    private lateinit var androidLog: MockedStatic<Log>

    @Before
    fun mockRuntimeLogging() {
        androidLog = mockStatic(Log::class.java)
    }

    @After
    fun releaseRuntimeLogging() {
        androidLog.close()
    }

    @Test
    fun `restored unsigned signing session becomes not submitted`() = runTest {
        stubSwap(saved(SwapStepExecutionLocal.State.SIGNING))
        assertTrue(recoveryInteractor.reconcile(7, "swap").isSuccess)
        verify(executionRepository).record("swap", "session", SwapStepExecution.State.NotSubmitted)
        verifyNoInteractions(rpcCalls, blockApi, eventsRepository)
    }

    @Test
    fun `active signer is never reset by a history observer`() = runTest {
        stubSwap(saved(SwapStepExecutionLocal.State.SIGNING))
        whenever(executionRepository.isActive("session")).thenReturn(true)
        assertTrue(recoveryInteractor.reconcile(7, "swap").isSuccess)
        verify(executionRepository, never()).record(any(), any(), any(), any(), any(), any(), any())
        verifyNoInteractions(rpcCalls, blockApi, eventsRepository)
    }

    @Test
    fun `a signed transaction absent from finalized block facts remains unresolved`() = runTest {
        stubSwap(saved(SwapStepExecutionLocal.State.SUBMISSION_UNKNOWN, signed = true))
        whenever(chainRegistry.getChain("chain")).thenReturn(chain)
        whenever(chain.id).thenReturn("chain")
        whenever(rpcCalls.getFinalizedHead("chain")).thenReturn("finalized")
        whenever(rpcCalls.getBlockHeader("chain", "finalized")).thenReturn(SignedBlock.Block.Header(numberRaw = "0xb", parentHash = null))
        whenever(rpcCalls.getBlockHeader("chain", "block")).thenReturn(SignedBlock.Block.Header(numberRaw = "0xa", parentHash = null))
        whenever(rpcCalls.getBlockHash("chain", BigInteger.TEN)).thenReturn("block")
        whenever(eventsRepository.getExtrinsicWithEvents("chain", "signed", "block")).thenReturn(null)
        assertTrue(recoveryInteractor.reconcile(7, "swap").isSuccess)
        verify(executionRepository, never()).record(any(), any(), any(), any(), any(), any(), any())
    }

    @Test
    fun `wallet mismatch cannot reconcile someone elses record`() = runTest {
        whenever(executionRepository.recoverySteps(metaAccountId = 8, swapId = "swap")).thenThrow(IllegalStateException("Wallet mismatch"))
        assertTrue(recoveryInteractor.reconcile(8, "swap").isFailure)
        verify(executionRepository).recoverySteps(metaAccountId = 8, swapId = "swap")
        verifyNoInteractions(rpcCalls, blockApi, eventsRepository)
    }

    @Test
    fun `finalized swap recovery records actual exact out input and actual commission from the same transaction`() = runTest {
        val assetIn = asset(chainId = "chain", id = 0)
        val assetOut = asset(chainId = "chain", id = 1)
        val original = saved(SwapStepExecutionLocal.State.SUBMISSION_UNKNOWN, signed = true)
        val feeEstimate = SwapFeeLocal(
            segmentIndex = 0,
            asset = AssetAndChainId(chainId = "chain", assetId = 1),
            amountInPlanks = "40",
            kind = SwapFeeLocal.Kind.SERVICE_COMMISSION,
            executingAccount = null,
            signingAccount = null,
        )
        val execution = checkNotNull(original.steps.single().execution).copy(
            executingAccount = sender.toHexString(),
            specifiedIn = false,
            confirmedFees = listOf(feeEstimate),
        )
        val step = original.steps.single().copy(
            route = listOf(route(fromChain = "chain", toChain = "chain", assetOutId = 1)),
            execution = execution,
        )
        stubSwap(SwapWithDetails(swap = original.swap, steps = listOf(step), orderLinks = original.orderLinks))
        stubFinalizedOrigin(events = listOf(event(moduleName = "System", name = "ExtrinsicSuccess")))
        whenever(chain.assetsById).thenReturn(mapOf(0 to assetIn, 1 to assetOut))
        whenever(assetSourceRegistry.sourceFor(assetIn)).thenReturn(inputSource)
        whenever(assetSourceRegistry.sourceFor(assetOut)).thenReturn(outputSource)
        whenever(inputSource.history).thenReturn(inputHistory)
        whenever(outputSource.history).thenReturn(outputHistory)
        val swapped = swapUpdate(assetIn = assetIn, assetOut = assetOut, account = sender)
        val unrelatedSwap = swapUpdate(assetIn = assetIn, assetOut = assetOut, account = otherAccount)
        whenever(inputHistory.fetchOperationsForBalanceChange(any(), any(), any(), any())).thenReturn(listOf(swapped, unrelatedSwap))
        val commission = transferUpdate(asset = assetOut, amount = 3, hash = "signed", from = sender, to = otherAccount)
        val unrelatedTransaction = transferUpdate(asset = assetOut, amount = 50, hash = "unrelated", from = sender, to = otherAccount)
        val incomingTransfer = transferUpdate(asset = assetOut, amount = 60, hash = "signed", from = otherAccount, to = sender)
        val wrongAsset = transferUpdate(asset = assetIn, amount = 70, hash = "signed", from = sender, to = otherAccount)
        val failedTransfer = transferUpdate(asset = assetOut, amount = 80, hash = "signed", from = sender, to = otherAccount, failed = true)
        whenever(outputHistory.fetchOperationsForBalanceChange(any(), any(), any(), any())).thenReturn(
            listOf(commission, unrelatedTransaction, incomingTransfer, wrongAsset, failedTransfer)
        )

        val result = recoveryInteractor.reconcile(7, "swap")

        assertTrue(result.exceptionOrNull()?.toString(), result.isSuccess)
        verify(executionRepository).record(
            swapId = "swap",
            sessionId = "session",
            state = SwapStepExecution.State.Completed(BigInteger.valueOf(97)),
            blockHash = "block",
            actualSpentAmountInPlanks = BigInteger.valueOf(8),
        )
        verifyNoInteractions(crossChainTransfersUseCase, accountRepository, blockApi)
    }

    @Test
    fun `a finalized failed proxy trade records failure despite outer extrinsic success`() = runTest {
        stubProxyOrigin(succeeded = false, crossChain = false)

        recoveryInteractor.reconcile(7, "swap").getOrThrow()

        verify(executionRepository).record(
            swapId = "swap",
            sessionId = "session",
            state = SwapStepExecution.State.Failed,
            hash = "signed",
            blockHash = "block",
        )
        verifyNoInteractions(assetSourceRegistry, crossChainTransfersUseCase)
    }

    @Test
    fun `a finalized failed proxy XCM does not wait for destination receipt`() = runTest {
        stubProxyOrigin(succeeded = false, crossChain = true)

        recoveryInteractor.reconcile(7, "swap").getOrThrow()

        verify(executionRepository).record(
            swapId = "swap",
            sessionId = "session",
            state = SwapStepExecution.State.Failed,
            hash = "signed",
            blockHash = "block",
        )
        verifyNoInteractions(assetSourceRegistry, crossChainTransfersUseCase)
    }

    @Test
    fun `a successful proxy call preserves the canonical message id`() = runTest {
        val step = stubProxyOrigin(succeeded = true, crossChain = true)

        val origin = recoverySource.findOrigin(step)

        assertEquals(SwapRecoveryOrigin.Executed(blockHash = "block", messageId = ByteArray(32) { 9 }.toHexString()), origin)
    }

    @Test
    fun `a failed proxy call for another executing account leaves the saved operation unknown`() = runTest {
        stubProxyOrigin(succeeded = false, crossChain = true, real = otherAccount)

        recoveryInteractor.reconcile(7, "swap").getOrThrow()

        verify(executionRepository, never()).record(any(), any(), any(), any(), any(), any(), any())
        verifyNoInteractions(assetSourceRegistry, crossChainTransfersUseCase)
    }

    @Test
    fun `missing proxy completion does not invent a failed execution`() = runTest {
        stubProxyOrigin(succeeded = false, crossChain = true, hasCompletion = false)

        assertTrue(recoveryInteractor.reconcile(7, "swap").isFailure)

        verify(executionRepository, never()).record(any(), any(), any(), any(), any(), any(), any())
        verifyNoInteractions(assetSourceRegistry, crossChainTransfersUseCase)
    }

    @Test
    fun `mixed nested call outcomes cannot prove the entire swap failed or completed`() = runTest {
        val original = saved(SwapStepExecutionLocal.State.SUBMISSION_UNKNOWN, signed = true)
        val step = original.steps.single().copy(
            execution = checkNotNull(original.steps.single().execution).copy(executingAccount = sender.toHexString()),
        )
        stubSwap(SwapWithDetails(swap = original.swap, steps = listOf(step), orderLinks = original.orderLinks))
        val completed = event(moduleName = "Utility", name = "ItemCompleted")
        val failed = event(moduleName = "Utility", name = "ItemFailed")
        val batched = event(moduleName = "Utility", name = "BatchCompletedWithErrors")
        val batchCompleted = event(moduleName = "Utility", name = "BatchCompleted")
        val batch = call(
            moduleName = "Utility",
            name = "force_batch",
            arguments = mapOf(
                "calls" to listOf(
                    call(moduleName = "AssetConversion", name = "swap_exact_tokens_for_tokens"),
                    call(moduleName = "Balances", name = "transfer_keep_alive"),
                )
            ),
        )
        stubFinalizedOrigin(events = listOf(completed, failed, batched, event("System", "ExtrinsicSuccess")), call = batch)
        whenever(metadata.modules).thenReturn(mapOf("Utility" to batched.module))
        whenever(batched.module.events).thenReturn(
            mapOf(
                "ItemCompleted" to completed.event,
                "ItemFailed" to failed.event,
                "BatchCompletedWithErrors" to batched.event,
                "BatchCompleted" to batchCompleted.event,
            )
        )

        val origin = recoverySource.findOrigin(checkNotNull(mapSwapRecoveryStepFromLocal(step)))

        assertEquals(SwapRecoveryOrigin.Unknown, origin)
        verifyNoInteractions(assetSourceRegistry, crossChainTransfersUseCase)
    }

    @Test
    fun `an old XCM id cannot replace a missing message in the finalized origin`() = runTest {
        stubCrossChainStep(messageId = ByteArray(32) { 1 }.toHexString())
        stubFinalizedOrigin(events = listOf(event(moduleName = "System", name = "ExtrinsicSuccess")))

        recoveryInteractor.reconcile(7, "swap").getOrThrow()

        verifyNoInteractions(accountRepository, crossChainTransfersUseCase)
        verify(executionRepository, never()).recordCrossChainTracking(any(), any(), any())
    }

    @Test
    fun `a destination cursor from another XCM id cannot prove receipt after a reorg`() = runTest {
        stubCrossChainStep(messageId = ByteArray(32) { 1 }.toHexString())
        stubFinalizedOrigin(
            events = listOf(
                event(moduleName = "PolkadotXcm", name = "Sent", arguments = listOf(null, null, null, ByteArray(32) { 2 })),
                event(moduleName = "System", name = "ExtrinsicSuccess"),
            )
        )

        recoveryInteractor.reconcile(7, "swap").getOrThrow()

        verifyNoInteractions(accountRepository, crossChainTransfersUseCase)
        verify(executionRepository, never()).recordCrossChainTracking(any(), any(), any())
    }

    @Test
    fun `finalized XCM origin restores the correct wallet beneficiary and completes with correlated received amount`() = runTest {
        val assetIn = asset(chainId = "chain", id = 0)
        val assetOut = asset(chainId = "destination", id = 2)
        val messageId = ByteArray(32) { 9 }
        stubCrossChainStep(messageId = null)
        stubFinalizedOrigin(
            events = listOf(
                event(moduleName = "PolkadotXcm", name = "Sent", arguments = listOf(null, null, null, messageId)),
                event(moduleName = "System", name = "ExtrinsicSuccess"),
            )
        )
        stubDestination(assetIn = assetIn, assetOut = assetOut)
        var restoredTransfer: AssetTransferBase? = null
        var restoredTracking: CrossChainTransferTracking? = null
        val arrival = CrossChainTransferArrival.Received(amount = BigInteger.valueOf(9), blockHash = "destination-block")
        whenever(crossChainTransfersUseCase.findTransferArrival(any(), any(), any())).thenAnswer { call ->
            restoredTransfer = call.getArgument(0)
            restoredTracking = call.getArgument(1)
            arrival
        }

        val result = recoveryInteractor.reconcile(7, "swap")

        assertTrue(result.exceptionOrNull()?.toString(), result.isSuccess)
        val transfer = checkNotNull(restoredTransfer)
        assertEquals(destination.addressOf(otherAccount), transfer.recipient)
        assertEquals(7L, transfer.metaAccountId)
        assertEquals(assetIn, transfer.originChainAsset)
        assertEquals(assetOut, transfer.destinationChainAsset)
        assertEquals(BigInteger.TEN, transfer.amountPlanks)
        val expectedTracking = CrossChainTransferTracking(
            destinationChainId = "destination",
            nextBlock = BigInteger.valueOf(20),
            messageId = messageId.toHexString(),
        )
        assertEquals(expectedTracking, restoredTracking)
        verify(executionRepository).recordCrossChainTracking("swap", "session", expectedTracking)
        verify(executionRepository).record(
            swapId = "swap",
            sessionId = "session",
            state = SwapStepExecution.State.Completed(BigInteger.valueOf(9)),
            blockHash = "block",
            actualSpentAmountInPlanks = BigInteger.TEN,
            destinationBlockHash = "destination-block",
        )
        verify(accountRepository, never()).getSelectedMetaAccount()
        verifyNoInteractions(assetSourceRegistry, blockApi)
    }

    @Test
    fun `a finalized matching failed XCM message records delivery failure instead of waiting forever`() = runTest {
        val assetIn = asset(chainId = "chain", id = 0)
        val assetOut = asset(chainId = "destination", id = 2)
        stubCrossChainStep(messageId = null)
        stubFinalizedOrigin(
            events = listOf(
                event(moduleName = "PolkadotXcm", name = "Sent", arguments = listOf(null, null, null, ByteArray(32) { 9 })),
                event(moduleName = "System", name = "ExtrinsicSuccess"),
            )
        )
        stubDestination(assetIn = assetIn, assetOut = assetOut)
        whenever(crossChainTransfersUseCase.findTransferArrival(any(), any(), any())).thenReturn(
            CrossChainTransferArrival.Failed(blockHash = "destination-block")
        )

        recoveryInteractor.reconcile(7, "swap").getOrThrow()

        verify(executionRepository).record(
            swapId = "swap",
            sessionId = "session",
            state = SwapStepExecution.State.DeliveryFailed,
            blockHash = "block",
            actualSpentAmountInPlanks = BigInteger.TEN,
            destinationBlockHash = "destination-block",
        )
    }

    private suspend fun stubDestination(assetIn: Chain.Asset, assetOut: Chain.Asset) {
        whenever(chain.assetsById).thenReturn(mapOf(0 to assetIn))
        whenever(chainRegistry.getChain("destination")).thenReturn(destination)
        whenever(destination.id).thenReturn("destination")
        whenever(destination.assetsById).thenReturn(mapOf(2 to assetOut))
        whenever(destination.addressPrefix).thenReturn(42)
        whenever(accountRepository.getMetaAccount(7)).thenReturn(wallet)
        whenever(wallet.accountIdIn(destination)).thenReturn(otherAccount)
    }

    private suspend fun stubCrossChainStep(messageId: String?) {
        val original = saved(SwapStepExecutionLocal.State.ORIGIN_EXECUTED, signed = true)
        val execution = checkNotNull(original.steps.single().execution).copy(
            executingAccount = sender.toHexString(),
            destinationChainId = "destination",
            nextDestinationBlock = "20",
            messageId = messageId,
        )
        val step = original.steps.single().copy(
            route = listOf(route(fromChain = "chain", toChain = "destination", assetOutId = 2)),
            execution = execution,
        )
        stubSwap(SwapWithDetails(swap = original.swap, steps = listOf(step), orderLinks = original.orderLinks))
    }

    private suspend fun stubProxyOrigin(
        succeeded: Boolean,
        crossChain: Boolean,
        real: AccountId = sender,
        hasCompletion: Boolean = true,
    ): SwapRecoveryStep {
        val original = saved(SwapStepExecutionLocal.State.SUBMISSION_UNKNOWN, signed = true)
        val execution = checkNotNull(original.steps.single().execution).copy(executingAccount = sender.toHexString())
        val step = original.steps.single().copy(
            route = listOf(route(fromChain = "chain", toChain = if (crossChain) "destination" else "chain", assetOutId = 1)),
            execution = execution,
        )
        stubSwap(SwapWithDetails(swap = original.swap, steps = listOf(step), orderLinks = original.orderLinks))
        val completion = event(
            moduleName = "Proxy",
            name = "ProxyExecuted",
            arguments = listOf(DictEnum.Entry(name = if (succeeded) "Ok" else "Err", value = null)),
        )
        val innerCall = if (crossChain) {
            call(moduleName = "PolkadotXcm", name = "limited_reserve_transfer_assets")
        } else {
            call(moduleName = "AssetConversion", name = "swap_exact_tokens_for_tokens")
        }
        val proxyCall = call(moduleName = "Proxy", name = "proxy", arguments = mapOf("real" to real, "call" to innerCall))
        val events = buildList {
            if (succeeded && crossChain) {
                add(event(moduleName = "PolkadotXcm", name = "Sent", arguments = listOf(null, null, null, ByteArray(32) { 9 })))
            }
            if (hasCompletion) add(completion)
            add(event(moduleName = "System", name = "ExtrinsicSuccess"))
        }
        stubFinalizedOrigin(events = events, call = proxyCall, signer = otherAccount)
        whenever(completion.module.events).thenReturn(mapOf("ProxyExecuted" to completion.event))
        whenever(metadata.modules).thenReturn(mapOf("Proxy" to completion.module))
        return checkNotNull(mapSwapRecoveryStepFromLocal(step))
    }

    private suspend fun stubFinalizedOrigin(
        events: List<GenericEvent.Instance>,
        call: GenericCall.Instance = call(moduleName = "AssetConversion", name = "swap_exact_tokens_for_tokens"),
        signer: AccountId = sender,
    ) {
        whenever(chainRegistry.getChain("chain")).thenReturn(chain)
        whenever(chain.id).thenReturn("chain")
        whenever(rpcCalls.getFinalizedHead("chain")).thenReturn("finalized")
        whenever(rpcCalls.getBlockHeader("chain", "finalized")).thenReturn(SignedBlock.Block.Header(numberRaw = "0xb", parentHash = null))
        whenever(rpcCalls.getBlockHeader("chain", "block")).thenReturn(SignedBlock.Block.Header(numberRaw = "0xa", parentHash = null))
        whenever(rpcCalls.getBlockHash("chain", BigInteger.TEN)).thenReturn("block")
        whenever(chainRegistry.getRuntimeProvider("chain")).thenReturn(runtimeProvider)
        whenever(runtimeProvider.get()).thenReturn(runtime)
        whenever(runtime.metadata).thenReturn(metadata)
        val extrinsic = ExtrinsicWithEvents(
            extrinsic = Extrinsic.Instance(
                type = Extrinsic.ExtrinsicType.Signed(
                    accountIdentifier = DictEnum.Entry(name = "Id", value = signer),
                    signature = null,
                    signedExtras = emptyMap(),
                ),
                call = call,
            ),
            extrinsicHash = "signed",
            events = events,
        )
        whenever(eventsRepository.getExtrinsicWithEvents("chain", "signed", "block")).thenReturn(extrinsic)
    }

    private fun call(moduleName: String, name: String, arguments: Map<String, Any?> = emptyMap()): GenericCall.Instance {
        val module = mock(Module::class.java)
        whenever(module.name).thenReturn(moduleName)
        val function = mock(MetadataFunction::class.java)
        whenever(function.name).thenReturn(name)
        return GenericCall.Instance(module = module, function = function, arguments = arguments)
    }

    private fun asset(chainId: String, id: Int): Chain.Asset {
        val asset = mock(Chain.Asset::class.java)
        whenever(asset.chainId).thenReturn(chainId)
        whenever(asset.id).thenReturn(id)
        return asset
    }

    private fun route(fromChain: String, toChain: String, assetOutId: Int) = SwapRouteEdgeLocal(
        exchangeType = if (fromChain == toChain) SwapExchangeTypeLocal.HYDRATION else SwapExchangeTypeLocal.CROSS_CHAIN,
        assetIn = AssetAndChainId(chainId = fromChain, assetId = 0),
        assetOut = AssetAndChainId(chainId = toChain, assetId = assetOutId),
        poolId = null,
    )

    private fun event(moduleName: String, name: String, arguments: List<Any?> = emptyList()): GenericEvent.Instance {
        val module = mock(Module::class.java)
        whenever(module.name).thenReturn(moduleName)
        val moduleIndex = listOf("System", "PolkadotXcm", "Proxy", "Utility").indexOf(moduleName)
        val eventIndex = listOf(
            "ExtrinsicSuccess",
            "ExtrinsicFailed",
            "Sent",
            "ProxyExecuted",
            "ItemCompleted",
            "ItemFailed",
            "BatchCompletedWithErrors",
            "BatchCompleted",
        ).indexOf(name)
        require(moduleIndex >= 0 && eventIndex >= 0)
        val metadataEvent = Event(name = name, index = moduleIndex to eventIndex, documentation = emptyList(), arguments = emptyList())
        return GenericEvent.Instance(module = module, event = metadataEvent, arguments = arguments)
    }

    private fun swapUpdate(assetIn: Chain.Asset, assetOut: Chain.Asset, account: AccountId) = RealtimeHistoryUpdate(
        txHash = "signed",
        status = Operation.Status.COMPLETED,
        type = RealtimeHistoryUpdate.Type.Swap(
            amountIn = ChainAssetWithAmount(chainAsset = assetIn, amount = BigInteger.valueOf(8)),
            amountOut = ChainAssetWithAmount(chainAsset = assetOut, amount = BigInteger.valueOf(100)),
            amountFee = ChainAssetWithAmount(chainAsset = assetIn, amount = BigInteger.ONE),
            senderId = account,
            receiverId = account,
        )
    )

    private fun transferUpdate(
        asset: Chain.Asset,
        amount: Int,
        hash: String,
        from: AccountId,
        to: AccountId,
        failed: Boolean = false,
    ) = RealtimeHistoryUpdate(
        txHash = hash,
        status = if (failed) Operation.Status.FAILED else Operation.Status.COMPLETED,
        type = RealtimeHistoryUpdate.Type.Transfer(
            senderId = from,
            recipientId = to,
            amountInPlanks = amount.toBigInteger(),
            chainAsset = asset,
        )
    )

    private suspend fun stubSwap(saved: SwapWithDetails) {
        val steps = saved.steps.mapNotNull(::mapSwapRecoveryStepFromLocal)
        whenever(executionRepository.recoverySteps(metaAccountId = 7, swapId = "swap")).thenReturn(steps)
    }

    private fun saved(state: SwapStepExecutionLocal.State, signed: Boolean = false): SwapWithDetails {
        val swap = SwapLocal(
            metaId = 7, id = "swap", amountIn = "10", estimatedAmountOut = "10", createdAt = 1,
            requestedAmount = "10", specifiedIn = true, slippage = 0.01, confirmedFees = emptyList(),
        )
        val execution = SwapStepExecutionLocal(
            sessionId = "session", confirmedFees = emptyList(), chainId = "chain", createdAt = 1, state = state,
            amountInPlanks = "10", estimatedAmountOutPlanks = "10", limitInPlanks = "1", specifiedIn = true,
            signedHash = if (signed) "signed" else null, blockHash = if (signed) "block" else null,
            receivedAmountInPlanks = null, executingAccount = null, signingAccount = null,
            executionType = if (signed) SwapStepExecutionLocal.ExecutionType.IMMEDIATE else null,
        )
        val step = SwapStepLocal(
            swapId = "swap",
            id = "0",
            position = 0,
            type = SwapStepLocal.Type.ON_CHAIN,
            route = listOf(route(fromChain = "chain", toChain = "chain", assetOutId = 1)),
            execution = execution,
        )
        return SwapWithDetails(swap = swap, steps = listOf(step), orderLinks = emptyList())
    }
}
