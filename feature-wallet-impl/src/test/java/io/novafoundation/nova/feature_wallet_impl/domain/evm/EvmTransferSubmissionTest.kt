package io.novafoundation.nova.feature_wallet_impl.domain.evm

import org.mockito.Mockito.never
import io.novafoundation.nova.feature_wallet_api.domain.TransferPurpose
import io.novafoundation.nova.feature_wallet_impl.data.source.EvmTrackingSource
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmissionCallbacks
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.SignedEvmTransaction
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.WalletRepository
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.whenever
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import java.math.BigInteger

@OptIn(ExperimentalCoroutinesApi::class)
class EvmTransferSubmissionTest {

    private val repository = mock(WalletRepository::class.java)

    private val tracking = mock(EvmTrackingSource::class.java)

    private val ethereum = mock(Chain::class.java).apply {
        `when`(id).thenReturn("ethereum")
        `when`(isEthereumBased).thenReturn(true)
    }

    private val hash = "0x1234"

    private val signedBytes = "0x01"

    private val transfer = mock(WeightedAssetTransfer::class.java).apply { `when`(originChain).thenReturn(ethereum) }

    private val submission = mock(ExtrinsicSubmission.Evm::class.java).apply {
        `when`(this.hash).thenReturn(this@EvmTransferSubmissionTest.hash)
        `when`(nonce).thenReturn(BigInteger.TEN)
    }

    private fun signedTransaction(broadcast: suspend () -> Unit): SignedEvmTransaction {
        return SignedEvmTransaction(submission = submission, signedBytes = signedBytes, broadcast = broadcast)
    }

    private fun subject(fresh: FreshEvmSubmissions, wallet: WalletRepository = repository): EvmTransferSubmission {
        return EvmTransferSubmission(
            walletRepository = wallet,
            tracking = tracking,
            freshSubmissions = fresh
        )
    }

    @Test
    fun `a second order cannot reuse a pending hash during broadcast or after restart`() = runTest {
        val firstOrder = mock(ExtrinsicSubmissionCallbacks::class.java)
        val secondOrder = mock(ExtrinsicSubmissionCallbacks::class.java)
        whenever(tracking.reserve(submission, transfer, TransferPurpose.STANDARD, firstOrder)).thenReturn(true)
        whenever(tracking.reserve(submission, transfer, TransferPurpose.STANDARD, secondOrder)).thenReturn(false)
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val initial = subject(fresh)
        val release = CompletableDeferred<Unit>()
        var broadcasts = 0
        val signed = signedTransaction {
            broadcasts++
            release.await()
            throw IllegalStateException("response lost")
        }
        val first = async(start = CoroutineStart.UNDISPATCHED) { initial.submit(signed, transfer, TransferPurpose.STANDARD, firstOrder) }
        val concurrent = initial.submit(signed, transfer, TransferPurpose.STANDARD, secondOrder)
        assertTrue(concurrent.exceptionOrNull() is IllegalStateException)
        verify(tracking, never()).reserve(submission, transfer, TransferPurpose.STANDARD, secondOrder)
        release.complete(Unit)
        assertTrue(first.await().exceptionOrNull() is EvmSubmissionException.Pending)

        val nextSession = FreshEvmSubmissions(testScheduler.timeSource)
        val restarted = subject(nextSession)
        val duplicate = restarted.submit(signed, transfer, TransferPurpose.STANDARD, secondOrder)
        assertTrue(duplicate.exceptionOrNull() is IllegalStateException)
        assertEquals(1, broadcasts)
        verify(secondOrder, never()).onBeforeBroadcast(any())
        verify(tracking, never()).discardRejected(any(), any())
    }

    @Test
    fun `deposit callback cancellation aborts submission without returning an ordinary failure`() = runTest {
        val callbacks = mock(ExtrinsicSubmissionCallbacks::class.java)
        whenever(tracking.reserve(submission, transfer, TransferPurpose.STANDARD, callbacks)).thenThrow(CancellationException("closed"))
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val subject = subject(fresh)
        val signed = signedTransaction { error("Unexpected broadcast") }

        val failure = runCatching { subject.submit(signed, transfer, TransferPurpose.STANDARD, callbacks) }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertTrue(fresh.backgroundKeys().first().isEmpty())
    }

    @Test
    fun `a node rejection keeps the deposit tracked because its hash can still be included`() = runTest {
        val callbacks = mock(ExtrinsicSubmissionCallbacks::class.java)
        whenever(tracking.reserve(submission, transfer, TransferPurpose.STANDARD, callbacks)).thenReturn(true)
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val subject = subject(fresh)
        val rejection = EvmSubmissionException.Rejected(hash, IllegalArgumentException())
        val signed = signedTransaction { throw rejection }

        val result = subject.submit(signed, transfer, TransferPurpose.STANDARD, callbacks)
        val pending = result.exceptionOrNull() as EvmSubmissionException.Pending
        assertEquals(hash, pending.hash)
        assertEquals(rejection, pending.cause)
        assertEquals(setOf(EvmTransferKey(chainId = ethereum.id, hash = hash)), fresh.backgroundKeys().first())
        verify(tracking, never()).discardRejected(any(), any())
    }

    @Test
    fun `a failed check after signing never reserves or broadcasts the deposit`() = runTest {
        val callbacks = mock(ExtrinsicSubmissionCallbacks::class.java)
        val expired = IllegalStateException("Order expired")
        whenever(callbacks.onSigned()).thenThrow(expired)
        val subject = subject(FreshEvmSubmissions(testScheduler.timeSource))
        val signed = signedTransaction { error("Unexpected broadcast") }

        assertEquals(expired, subject.submit(signed, transfer, TransferPurpose.STANDARD, callbacks).exceptionOrNull())
        verifyNoInteractions(tracking)
    }

    @Test
    fun `failure to discard a rejected transfer keeps it pending`() = runTest {
        val storageFailure = IllegalStateException("database unavailable")
        whenever(tracking.reserve(submission, transfer, TransferPurpose.STANDARD)).thenReturn(true)
        whenever(tracking.discardRejected(ethereum.id, hash)).thenThrow(storageFailure)
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val subject = subject(fresh)
        val signed = signedTransaction { throw EvmSubmissionException.Rejected(hash, IllegalArgumentException()) }

        val pending = subject.submit(signed, transfer, TransferPurpose.STANDARD).exceptionOrNull() as EvmSubmissionException.Pending
        assertEquals(storageFailure, pending.cause)
    }

    @Test
    fun `a cancelled screen finishes the reserved broadcast and a repeat resends the same hash`() = runTest {
        `when`(tracking.reserve(submission, transfer, TransferPurpose.STANDARD)).thenReturn(true, false)
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val release = CompletableDeferred<Unit>()
        var broadcasts = 0
        val subject = subject(fresh)
        val signed = signedTransaction {
            if (broadcasts == 0) {
                verify(tracking).reserve(submission, transfer, TransferPurpose.STANDARD)
                assertEquals(setOf(EvmTransferKey(chainId = ethereum.id, hash = hash)), fresh.backgroundKeys().first())
            }
            broadcasts++
            release.await()
        }
        val screen = launch(start = CoroutineStart.UNDISPATCHED) { subject.submit(signed, transfer, TransferPurpose.STANDARD) }
        screen.cancel()
        release.complete(Unit)
        screen.join()

        fresh.remove(EvmTransferKey(chainId = ethereum.id, hash = hash))
        val duplicate = subject.submit(signed, transfer, TransferPurpose.STANDARD)
        assertTrue(duplicate.isSuccess)
        assertTrue(fresh.backgroundKeys().first().isEmpty())
        assertEquals(2, broadcasts)
    }

    @Test
    fun `durable confirmation wins a race with a node rejection and protects the gift key`() = runTest {
        `when`(tracking.reserve(submission, transfer, TransferPurpose.GIFT_FUNDING)).thenReturn(true)
        `when`(tracking.discardRejected(ethereum.id, hash)).thenReturn(false)
        val included = EvmTransferOutcome.Included(successful = true, fee = BigInteger.TEN, blockHash = "0xblock", blockNumber = BigInteger.ONE)
        `when`(tracking.resolvedOutcome(ethereum.id, hash)).thenReturn(included)
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val subject = subject(fresh)
        val signed = signedTransaction { throw EvmSubmissionException.Rejected(hash, IllegalArgumentException()) }

        assertEquals(submission, subject.submit(signed, transfer, TransferPurpose.GIFT_FUNDING).getOrThrow())
    }

    @Test
    fun `overlapping callers observe the same definitive rejection`() = runTest {
        `when`(tracking.reserve(submission, transfer, TransferPurpose.STANDARD)).thenReturn(true)
        `when`(tracking.discardRejected(ethereum.id, hash)).thenReturn(true)
        val rejection = EvmSubmissionException.Rejected(hash, IllegalStateException("invalid sender"))
        val release = CompletableDeferred<Unit>()
        var broadcasts = 0
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val subject = subject(fresh)
        val signed = signedTransaction {
            broadcasts++
            release.await()
            throw rejection
        }

        val first = async(start = CoroutineStart.UNDISPATCHED) { subject.submit(signed, transfer, TransferPurpose.STANDARD) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { subject.submit(signed, transfer, TransferPurpose.STANDARD) }
        release.complete(Unit)

        assertEquals(rejection, first.await().exceptionOrNull())
        assertEquals(rejection, second.await().exceptionOrNull())
        assertEquals(1, broadcasts)
        verify(tracking).discardRejected(ethereum.id, hash)
    }

    @Test
    fun `cancellation before handoff and failed reservation never send`() = runTest {
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val subject = subject(fresh)
        val signed = signedTransaction { error("Must not broadcast before reservation") }
        launch {
            cancel()
            subject.submit(signed, transfer, TransferPurpose.GIFT_SPEND)
        }.join()
        verifyNoInteractions(repository, tracking)

        val unavailable = IllegalStateException("storage offline")
        `when`(tracking.reserve(submission, transfer, TransferPurpose.GIFT_SPEND, signedBytes = signedBytes)).thenThrow(unavailable)
        assertEquals(unavailable, subject.submit(signed, transfer, TransferPurpose.GIFT_SPEND).exceptionOrNull())
    }

    @Test
    fun `only definitive rejection releases the reserved hash for a retry`() = runTest {
        `when`(tracking.reserve(submission, transfer, TransferPurpose.GIFT_SPEND, signedBytes = signedBytes)).thenReturn(true)
        `when`(tracking.discardRejected(ethereum.id, hash)).thenReturn(true)
        val rejected = EvmSubmissionException.Rejected(hash, IllegalArgumentException("invalid sender"))
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val subject = subject(fresh)
        val signed = signedTransaction { throw rejected }

        assertEquals(rejected, subject.submit(signed, transfer, TransferPurpose.GIFT_SPEND).exceptionOrNull())
        verify(tracking).discardRejected(ethereum.id, hash)
        assertTrue(fresh.backgroundKeys().first().isEmpty())
    }

    @Test
    fun `a lost response preserves the reservation and a new session sends only the same hash again`() = runTest {
        `when`(tracking.reserve(submission, transfer, TransferPurpose.GIFT_FUNDING)).thenReturn(true, false)
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val initial = subject(fresh)
        var broadcasts = 0
        val signed = signedTransaction {
            broadcasts++
            throw IllegalStateException("response lost")
        }

        val first = initial.submit(signed, transfer, TransferPurpose.GIFT_FUNDING)
        assertTrue(first.exceptionOrNull() is EvmSubmissionException.Pending)
        assertEquals(setOf(EvmTransferKey(chainId = ethereum.id, hash = hash)), fresh.backgroundKeys().first())

        val nextSession = FreshEvmSubmissions(testScheduler.timeSource)
        val restarted = subject(nextSession)
        val duplicate = restarted.submit(signed, transfer, TransferPurpose.GIFT_FUNDING)
        assertTrue(duplicate.exceptionOrNull() is EvmSubmissionException.Pending)
        assertEquals(2, broadcasts)
        assertTrue(nextSession.backgroundKeys().first().isEmpty())
        verify(tracking, never()).discardRejected(ethereum.id, hash)
    }

    @Test
    fun `a rejected resend keeps the reservation because the first broadcast can still be included`() = runTest {
        whenever(tracking.reserve(submission, transfer, TransferPurpose.STANDARD)).thenReturn(false)
        val subject = subject(FreshEvmSubmissions(testScheduler.timeSource))
        val signed = signedTransaction { throw EvmSubmissionException.Rejected(hash, IllegalArgumentException("insufficient funds")) }

        assertTrue(subject.submit(signed, transfer, TransferPurpose.STANDARD).exceptionOrNull() is EvmSubmissionException.Pending)
        verify(tracking, never()).discardRejected(any(), any())
    }

    @Test
    fun `an existing reservation with an unreadable outcome is still pending`() = runTest {
        `when`(tracking.reserve(submission, transfer, TransferPurpose.GIFT_SPEND, signedBytes = signedBytes)).thenReturn(false)
        `when`(tracking.resolvedOutcome(ethereum.id, hash)).thenThrow(IllegalStateException("database busy"))
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val subject = subject(fresh)
        val signed = signedTransaction { error("Unexpected broadcast") }

        val result = subject.submit(signed, transfer, TransferPurpose.GIFT_SPEND)

        assertTrue(result.exceptionOrNull() is EvmSubmissionException.Pending)
        verify(tracking, never()).discardRejected(ethereum.id, hash)
    }

    @Test
    fun `waiter times out and later replays the confirmed receipt for the same hash`() = runTest {
        val receipts = MutableStateFlow<EvmTransferOutcome?>(null)
        val trackingRepository = object : WalletRepository by repository {
            override suspend fun awaitEvmSubmission(chainId: String, hash: String) = receipts.filterNotNull().first()
        }
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val tracked = subject(fresh, trackingRepository)
        val timeout = tracked.awaitInclusion(ethereum, hash).exceptionOrNull() as EvmSubmissionException.Pending
        assertEquals(hash, timeout.hash)
        assertEquals(120.seconds.inWholeMilliseconds, testScheduler.currentTime)

        val included = EvmTransferOutcome.Included(successful = true, fee = BigInteger.TEN, blockHash = "0xblock", blockNumber = BigInteger.ONE)
        receipts.value = included
        assertEquals(included, tracked.awaitInclusion(ethereum, hash).getOrThrow())
    }

    @Test
    fun `reverts and consumed nonces report distinct failures for the submitted hash`() = runTest {
        val reverted = EvmTransferOutcome.Included(successful = false, fee = BigInteger.TEN, blockHash = "0xblock", blockNumber = BigInteger.ONE)
        `when`(repository.awaitEvmSubmission(ethereum.id, hash)).thenReturn(reverted, EvmTransferOutcome.Dropped(BigInteger.ONE))
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val tracked = subject(fresh)
        assertTrue(tracked.awaitInclusion(ethereum, hash).exceptionOrNull() is EvmSubmissionException.Reverted)
        assertTrue(tracked.awaitInclusion(ethereum, hash).exceptionOrNull() is EvmSubmissionException.Dropped)
    }
}
