package io.novafoundation.nova.feature_wallet_impl.domain.evm

import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.times
import io.novafoundation.nova.feature_wallet_impl.data.source.EvmTrackingSource
import io.novafoundation.nova.common.utils.coroutines.RootScope
import io.novafoundation.nova.common.utils.sequrity.AutomaticInteractionGate
import io.novafoundation.nova.core_db.dao.OperationDao
import io.novafoundation.nova.core_db.model.operation.EvmTransferTrackingLocal
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal
import io.novafoundation.nova.core_db.model.operation.TransferOperationJoin
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransactionService
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.connection.ChainConnection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.math.BigInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class EvmTransferTrackerTest {

    private val row = EvmTransferTrackingLocal("ethereum", "0x1234", "0x5678", 6.toBigInteger(), System.currentTimeMillis())

    private val tracked = MutableStateFlow(listOf(row))

    private val legacy = MutableStateFlow(emptyList<TransferOperationJoin>())

    private val chains = MutableStateFlow(emptyMap<String, Chain>())

    private val allowed = MutableStateFlow(false)

    private val ethereum = mock(Chain::class.java).apply { `when`(isEthereumBased).thenReturn(true) }

    private val dao = mock(OperationDao::class.java).apply {
        `when`(observePendingEvmTransfers()).thenReturn(tracked)
        `when`(observeLegacyPendingTransfers()).thenReturn(legacy)
    }

    private val registry = mock(ChainRegistry::class.java).apply { `when`(chainsById).thenReturn(chains) }

    private val gate = mock(AutomaticInteractionGate::class.java).apply { `when`(isInteractionAllowedFlow).thenReturn(allowed) }

    private val source = EvmTrackingSource(operations = dao, chainRegistry = registry)

    private val serviceDelegate = mock(EvmTransactionService::class.java)

    private val rootScope = mock(RootScope::class.java)

    private fun tracker(service: EvmTransactionService, fresh: FreshEvmSubmissions) = EvmTransferTracker(
        trackingSource = source,
        chainRegistry = registry,
        transactionService = service,
        interactionGate = gate,
        rootScope = rootScope,
        freshSubmissions = fresh
    )

    @Test
    fun `starts once when unlocked and the chain becomes available`() = runTest {
        val service = RecordingTransactionService(serviceDelegate)
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val tracker = tracker(service, fresh)
        backgroundScope.launch { tracker.run() }
        runCurrent()
        assertTrue(service.nonces.isEmpty())

        allowed.value = true
        runCurrent()
        assertTrue(service.nonces.isEmpty())

        chains.value = mapOf(row.chainId to ethereum)
        runCurrent()
        tracked.value = listOf(row, row)
        runCurrent()

        assertEquals(listOf(row.nonce), service.nonces)
        verify(dao).resolveEvmTransfer(row.chainId, row.hash, OperationBaseLocal.Status.COMPLETED, 50.toBigInteger(), "block", 17.toBigInteger())
    }

    @Test
    fun `transient persistence failure retries the same receipt without restarting the watch`() = runTest {
        chains.value = mapOf(row.chainId to ethereum)
        val service = RecordingTransactionService(serviceDelegate)
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val tracker = tracker(service, fresh)
        val status = OperationBaseLocal.Status.COMPLETED
        val fee = 50.toBigInteger()
        val block = 17.toBigInteger()
        `when`(dao.resolveEvmTransfer(row.chainId, row.hash, status, fee, "block", block))
            .thenThrow(IllegalStateException("database busy"))
            .thenReturn(Unit)

        backgroundScope.launch { tracker.run() }
        allowed.value = true
        advanceTimeBy(1_001)
        runCurrent()

        verify(dao, times(2)).resolveEvmTransfer(row.chainId, row.hash, status, fee, "block", block)
        assertEquals(listOf(row.nonce), service.nonces)
    }

    @Test
    fun `checks remaining pending records again on foreground unlock`() = runTest {
        chains.value = mapOf(row.chainId to ethereum)
        val service = RecordingTransactionService(serviceDelegate, outcome = null)
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val tracker = tracker(service, fresh)
        backgroundScope.launch { tracker.run() }

        allowed.value = true
        runCurrent()
        allowed.value = false
        runCurrent()
        allowed.value = true
        runCurrent()

        assertEquals(listOf(row.nonce, row.nonce), service.nonces)
    }

    @Test
    fun `only this session broadcasts start or extend their own background window after unlock`() = runTest {
        val old = row.copy(hash = "0xdead", submittedAt = row.submittedAt - 600_000)
        val restored = row.copy(hash = "0xfeed")
        tracked.value = listOf(old, restored, row)
        chains.value = mapOf(row.chainId to ethereum)
        val active = mutableSetOf<String>()
        val started = mutableListOf<String>()
        val delegate = mock(EvmTransactionService::class.java)
        val service = RecordingTransactionService(delegate, onWatch = { hash ->
            started += hash
            active += hash
            try {
                awaitCancellation()
            } finally {
                active -= hash
            }
        })
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val tracker = tracker(service, fresh)
        backgroundScope.launch { tracker.run() }
        runCurrent()
        advanceTimeBy(40_000)
        assertTrue(active.isEmpty())

        allowed.value = true
        runCurrent()
        assertEquals(setOf(old.hash, restored.hash, row.hash), active)

        fresh.register(EvmTransferKey(chainId = row.chainId, hash = row.hash), 120.seconds)
        allowed.value = false
        runCurrent()
        assertEquals(setOf(row.hash), active)
        advanceTimeBy(29_000)
        val broadcast = row.copy(hash = "0xf00d")
        tracked.value += broadcast
        val duringGrace = EvmTransferKey(chainId = broadcast.chainId, hash = broadcast.hash)
        fresh.register(duringGrace, 120.seconds)
        runCurrent()
        assertEquals(setOf(row.hash, broadcast.hash), active)
        assertEquals(1, started.count { it == row.hash })

        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(setOf(broadcast.hash), active)
        advanceTimeBy(10_000)
        fresh.broadcastFinished(duringGrace)
        runCurrent()
        advanceTimeBy(19_000)
        runCurrent()
        assertEquals(setOf(broadcast.hash), active)
        advanceTimeBy(11_000)
        runCurrent()
        assertTrue(active.isEmpty())

        val later = row.copy(hash = "0xcafe")
        tracked.value += later
        fresh.register(EvmTransferKey(chainId = later.chainId, hash = later.hash), 120.seconds)
        runCurrent()
        assertEquals(setOf(later.hash), active)

        allowed.value = true
        runCurrent()
        assertEquals(setOf(old.hash, restored.hash, row.hash, broadcast.hash, later.hash), active)
    }

    @Test
    fun `only a pending recent WSS-only chain requests a background socket`() = runTest {
        val http = row.copy(chainId = "http")
        val old = row.copy(chainId = "old", submittedAt = 0)
        val disabled = row.copy(chainId = "disabled")
        tracked.value = listOf(row, http, old, disabled)
        val wssChain = configuredChain("wss://node.example")
        val httpsChain = configuredChain("https://node.example")
        val disabledChain = configuredChain("wss://disabled.example", Chain.ConnectionState.DISABLED)
        chains.value = mapOf(row.chainId to wssChain, http.chainId to httpsChain, old.chainId to wssChain, disabled.chainId to disabledChain)

        val activeConnection = mock(ChainConnection::class.java)
        val otherConnection = mock(ChainConnection::class.java)
        `when`(registry.getConnectionOrNull(row.chainId)).thenReturn(activeConnection)
        listOf(http, old, disabled).forEach { `when`(registry.getConnectionOrNull(it.chainId)).thenReturn(otherConnection) }
        val service = RecordingTransactionService(serviceDelegate, onWatch = { awaitCancellation() })
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val tracker = tracker(service, fresh)
        backgroundScope.launch { tracker.run() }
        runCurrent()
        allowed.value = true
        runCurrent()
        verify(activeConnection, never()).keepActiveInBackground()

        fresh.register(EvmTransferKey(chainId = row.chainId, hash = row.hash), 120.seconds)
        fresh.register(EvmTransferKey(chainId = http.chainId, hash = http.hash), 120.seconds)
        allowed.value = false
        runCurrent()
        verify(activeConnection).keepActiveInBackground()
        verify(otherConnection, never()).keepActiveInBackground()
        verify(registry, never()).getConnectionOrNull(disabled.chainId)
    }

    private fun configuredChain(url: String, state: Chain.ConnectionState = Chain.ConnectionState.LIGHT_SYNC): Chain {
        val node = Chain.Node("chain", url, "node", 0, false)
        val nodeList = Chain.Nodes(Chain.Nodes.AutoBalanceStrategy.ROUND_ROBIN, Chain.Nodes.NodeSelectionStrategy.AutoBalance, listOf(node))
        return mock(Chain::class.java).apply {
            `when`(isEthereumBased).thenReturn(true)
            `when`(nodes).thenReturn(nodeList)
            `when`(connectionState).thenReturn(state)
        }
    }

    @Test
    fun `on restart all transfer types only resume observation of the stored hash`() = runTest {
        val funding = row.copy(hash = "funding", purpose = EvmTransferTrackingLocal.Purpose.GIFT_FUNDING)
        val spend = row.copy(hash = "spend", purpose = EvmTransferTrackingLocal.Purpose.GIFT_SPEND)
        val deposit = row.copy(
            hash = "deposit",
            purpose = EvmTransferTrackingLocal.Purpose.SWAP_DEPOSIT,
            submittedAt = row.submittedAt - 25.hours.inWholeMilliseconds,
        )
        tracked.value = listOf(row, funding, spend, deposit)
        chains.value = mapOf(row.chainId to ethereum)
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val watched = mutableListOf<String>()
        val service = RecordingTransactionService(
            unusedMethods = serviceDelegate,
            outcome = null,
            onWatch = { watched.add(it) }
        )
        val tracker = tracker(service, fresh)

        allowed.value = true
        backgroundScope.launch { tracker.run() }
        runCurrent()

        assertEquals(listOf(row.hash, funding.hash, spend.hash, deposit.hash), watched)
        assertEquals(listOf(spend.hash, deposit.hash), service.staleNonceChecks)
        verifyNoInteractions(serviceDelegate)
    }

    @Test
    fun `an unconfirmed gift claim is sent again with the same bytes and stops after its receipt`() = runTest {
        val claim = row.copy(
            hash = "spend",
            purpose = EvmTransferTrackingLocal.Purpose.GIFT_SPEND,
            signedBytes = "0x01",
            submittedAt = System.currentTimeMillis(),
        )
        tracked.value = listOf(claim, row)
        chains.value = mapOf(row.chainId to ethereum)
        var receiptDelay = 30_000L
        val service = RecordingTransactionService(serviceDelegate, onWatch = { delay(receiptDelay) })
        val tracker = tracker(service, FreshEvmSubmissions(testScheduler.timeSource))
        backgroundScope.launch { tracker.run() }
        allowed.value = true
        advanceTimeBy(70_000)
        verifyNoInteractions(serviceDelegate)

        receiptDelay = 120_000L
        allowed.value = false
        runCurrent()
        allowed.value = true
        advanceTimeBy(70_000)
        verify(serviceDelegate).rebroadcast(row.chainId, "0x01", "spend")
        verifyNoMoreInteractions(serviceDelegate)
    }

    private class RecordingTransactionService(
        unusedMethods: EvmTransactionService,
        private val outcome: EvmTransferOutcome? = EvmTransferOutcome.Included(
            successful = true,
            fee = 50.toBigInteger(),
            blockHash = "block",
            blockNumber = 17.toBigInteger()
        ),
        private val onWatch: suspend (String) -> Unit = {}
    ) : EvmTransactionService by unusedMethods {

        val nonces = mutableListOf<BigInteger?>()

        val staleNonceChecks = mutableListOf<String>()

        override suspend fun trackTransfer(
            chain: Chain,
            hash: String,
            senderAddress: String,
            nonce: BigInteger?,
            age: Duration,
            recheckStaleNonce: Boolean
        ): EvmTransferOutcome? {
            onWatch(hash)
            nonces += nonce
            if (recheckStaleNonce) staleNonceChecks += hash
            return outcome
        }
    }
}
