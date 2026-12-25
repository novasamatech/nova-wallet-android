package io.novafoundation.nova.feature_account_impl.data.extrinsic

import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmissionCallbacks
import io.novasama.substrate_sdk_android.wsrpc.exception.RpcException
import java.io.IOException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

private val BROADCAST_TIMEOUT = 30.seconds

@Throws(IOException::class, RpcException::class)
internal suspend fun ExtrinsicSubmissionCallbacks.broadcastRecorded(
    submission: ExtrinsicSubmission,
    broadcast: suspend () -> Unit,
) {
    currentCoroutineContext().ensureActive()
    onSigned()
    onBeforeBroadcast(submission)

    // Once recorded, leaving the screen must not dequeue the one-shot RPC while the socket reconnects.
    withContext(NonCancellable) {
        withTimeoutOrNull(BROADCAST_TIMEOUT) { broadcast() }
            ?: throw IOException("Timed out waiting for the recorded transaction")
    }
    currentCoroutineContext().ensureActive()
}
