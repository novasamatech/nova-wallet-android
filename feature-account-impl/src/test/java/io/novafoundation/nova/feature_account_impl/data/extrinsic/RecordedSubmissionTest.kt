package io.novafoundation.nova.feature_account_impl.data.extrinsic

import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmissionCallbacks
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class RecordedSubmissionTest {

    private val submission = mock(ExtrinsicSubmission.Substrate::class.java)

    @Test
    fun `closing the screen while the signed RPC is queued allows one broadcast and propagates cancellation`() = runTest {
        val queued = CompletableDeferred<Unit>()
        val connected = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val callbacks = ExtrinsicSubmissionCallbacks {
            assertSame(submission, it)
            events.add("recorded")
        }

        val screen = launch {
            callbacks.broadcastRecorded(submission) {
                queued.complete(Unit)
                connected.await()
                events.add("broadcast")
            }
            events.add("returned to screen")
        }
        queued.await()
        screen.cancel()
        connected.complete(Unit)
        screen.join()

        assertTrue(screen.isCancelled)
        assertEquals(listOf("recorded", "broadcast"), events)
    }

    @Test
    fun `cancellation before recording never starts the RPC`() = runTest {
        var recorded = false
        var sent = false
        val callbacks = ExtrinsicSubmissionCallbacks { recorded = true }

        launch {
            cancel()
            callbacks.broadcastRecorded(submission) { sent = true }
        }.join()

        assertFalse(recorded)
        assertFalse(sent)
    }

    @Test
    fun `a failed check after signing prevents recording and broadcast`() = runTest {
        val failure = IOException("Order expired")
        var recorded = false
        var sent = false
        val callbacks = object : ExtrinsicSubmissionCallbacks {

            override suspend fun onSigned() = throw failure

            override suspend fun onBeforeBroadcast(submission: ExtrinsicSubmission) {
                recorded = true
            }
        }

        val result = runCatching { callbacks.broadcastRecorded(submission) { sent = true } }

        assertSame(failure, result.exceptionOrNull())
        assertFalse(recorded)
        assertFalse(sent)
    }

    @Test
    fun `a storage failure prevents broadcast`() = runTest {
        val failure = IOException("Could not store hash")
        val callbacks = ExtrinsicSubmissionCallbacks { throw failure }
        var sent = false

        val result = runCatching { callbacks.broadcastRecorded(submission) { sent = true } }

        assertSame(failure, result.exceptionOrNull())
        assertFalse(sent)
    }

    @Test
    fun `a lost RPC response times out without retrying`() = runTest {
        val callbacks = ExtrinsicSubmissionCallbacks {}
        var attempts = 0

        val result = runCatching {
            callbacks.broadcastRecorded(submission) {
                attempts++
                awaitCancellation()
            }
        }

        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(1, attempts)
    }
}
