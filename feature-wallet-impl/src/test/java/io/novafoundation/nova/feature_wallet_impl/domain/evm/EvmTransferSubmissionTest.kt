package io.novafoundation.nova.feature_wallet_impl.domain.evm

import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.SignedEvmTransaction
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.WalletRepository
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlin.time.Duration.Companion.seconds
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
    private val ethereum = mock(Chain::class.java).apply {
        `when`(id).thenReturn("ethereum")
        `when`(isEthereumBased).thenReturn(true)
    }
    private val hash = "0x1234"
    private val transfer = mock(WeightedAssetTransfer::class.java).apply { `when`(originChain).thenReturn(ethereum) }
    private val submission = mock(ExtrinsicSubmission::class.java).apply {
        `when`(this.hash).thenReturn(this@EvmTransferSubmissionTest.hash)
        `when`(evmNonce).thenReturn(BigInteger.TEN)
    }

    @Test
    fun `a cancelled screen finishes the reserved broadcast exactly once`() = runTest {
        `when`(repository.reserveEvmTransfer(hash, transfer, BigInteger.TEN, true)).thenReturn(true, false)
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val release = CompletableDeferred<Unit>()
        var broadcasts = 0
        val signed = SignedEvmTransaction(submission) {
            verify(repository).reserveEvmTransfer(hash, transfer, BigInteger.TEN, true)
            assertEquals(setOf(EvmTransferKey(ethereum.id, hash)), fresh.backgroundKeys().first())
            broadcasts++
            release.await()
        }
        val subject = EvmTransferSubmission(repository, fresh)
        val screen = launch(start = CoroutineStart.UNDISPATCHED) { subject.submit(signed, transfer, recordHistory = true) }
        screen.cancel()
        release.complete(Unit)
        screen.join()

        fresh.remove(EvmTransferKey(ethereum.id, hash))
        assertEquals(submission, subject.submit(signed, transfer, recordHistory = true).getOrThrow())
        assertTrue(fresh.backgroundKeys().first().isEmpty())
        assertEquals(1, broadcasts)
    }

    @Test
    fun `overlapping callers observe the same definitive rejection`() = runTest {
        `when`(repository.reserveEvmTransfer(hash, transfer, BigInteger.TEN, true)).thenReturn(true)
        val rejection = EvmSubmissionException.Rejected(hash, IllegalStateException("invalid sender"))
        val release = CompletableDeferred<Unit>()
        var broadcasts = 0
        val signed = SignedEvmTransaction(submission) {
            broadcasts++
            release.await()
            throw rejection
        }
        val subject = EvmTransferSubmission(repository, FreshEvmSubmissions(testScheduler.timeSource))

        val first = async(start = CoroutineStart.UNDISPATCHED) { subject.submit(signed, transfer, true) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { subject.submit(signed, transfer, true) }
        release.complete(Unit)

        assertEquals(rejection, first.await().exceptionOrNull())
        assertEquals(rejection, second.await().exceptionOrNull())
        assertEquals(1, broadcasts)
        verify(repository).discardRejectedEvmSubmission(ethereum.id, hash)
    }

    @Test
    fun `cancellation before handoff and failed reservation never send`() = runTest {
        val signed = SignedEvmTransaction(submission) { throw AssertionError("Unexpected broadcast") }
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val subject = EvmTransferSubmission(repository, fresh)
        launch {
            cancel()
            subject.submit(signed, transfer, recordHistory = false)
        }.join()
        verifyNoInteractions(repository)

        val unavailable = IllegalStateException("storage offline")
        `when`(repository.reserveEvmTransfer(hash, transfer, BigInteger.TEN, false)).thenThrow(unavailable)
        assertEquals(unavailable, subject.submit(signed, transfer, recordHistory = false).exceptionOrNull())
    }

    @Test
    fun `only definitive rejection releases the reserved hash for a retry`() = runTest {
        `when`(repository.reserveEvmTransfer(hash, transfer, BigInteger.TEN, false)).thenReturn(true)
        val uncertain = SignedEvmTransaction(submission) { throw IllegalStateException("response lost") }
        val rejected = EvmSubmissionException.Rejected(hash, IllegalArgumentException("invalid sender"))
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val subject = EvmTransferSubmission(repository, fresh)

        assertTrue(subject.submit(uncertain, transfer, false).exceptionOrNull() is EvmSubmissionException.Pending)
        assertEquals(setOf(EvmTransferKey(ethereum.id, hash)), fresh.backgroundKeys().first())
        val signed = SignedEvmTransaction(submission) { throw rejected }
        assertEquals(rejected, subject.submit(signed, transfer, false).exceptionOrNull())
        verify(repository).discardRejectedEvmSubmission(ethereum.id, hash)
        assertTrue(fresh.backgroundKeys().first().isEmpty())
    }

    @Test
    fun `waiter times out and later replays the confirmed receipt for the same hash`() = runTest {
        val receipts = MutableStateFlow<EvmTransferOutcome?>(null)
        val trackingRepository = object : WalletRepository by repository {
            override suspend fun awaitEvmSubmission(chainId: String, hash: String) = receipts.filterNotNull().first()
        }
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val tracked = EvmTransferSubmission(trackingRepository, fresh)
        val timeout = tracked.awaitInclusion(ethereum, hash).exceptionOrNull() as EvmSubmissionException.Pending
        assertEquals(hash, timeout.hash)
        assertEquals(120.seconds.inWholeMilliseconds, testScheduler.currentTime)

        val included = EvmTransferOutcome.Included(true, BigInteger.TEN, "0xblock", BigInteger.ONE)
        receipts.value = included
        assertEquals(included, tracked.awaitInclusion(ethereum, hash).getOrThrow())
    }

    @Test
    fun `reverts and consumed nonces report distinct failures for the submitted hash`() = runTest {
        val reverted = EvmTransferOutcome.Included(false, BigInteger.TEN, "0xblock", BigInteger.ONE)
        `when`(repository.awaitEvmSubmission(ethereum.id, hash)).thenReturn(reverted, EvmTransferOutcome.Dropped)
        val fresh = FreshEvmSubmissions(testScheduler.timeSource)
        val tracked = EvmTransferSubmission(repository, fresh)
        assertTrue(tracked.awaitInclusion(ethereum, hash).exceptionOrNull() is EvmSubmissionException.Reverted)
        assertTrue(tracked.awaitInclusion(ethereum, hash).exceptionOrNull() is EvmSubmissionException.Dropped)
    }
}
