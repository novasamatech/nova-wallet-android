package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.runtime.network.rpc.RpcCalls
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

// The step has already executed, so a slow chain or node must not abandon the rest of the route.
private val FINALITY_TIMEOUT = 15.minutes

class SwapFinalitySource @Inject constructor(private val rpcCalls: RpcCalls) {

    @Throws(IOException::class)
    suspend fun awaitFinalized(chainId: String, blockHash: String) {
        var lastFailure: Throwable? = null
        val isCanonical = withTimeoutOrNull(FINALITY_TIMEOUT) {
            while (true) {
                val result = runCatchingCancellable { isCanonicalOrNull(chainId, blockHash) }
                lastFailure = result.exceptionOrNull()
                result.getOrNull()?.let { return@withTimeoutOrNull it }
                delay(3.seconds)
            }
        }
        when (isCanonical) {
            true -> Unit
            false -> throw IOException("The swap inclusion was reorganized")
            else -> throw IOException("The swap block has not finalized yet", lastFailure)
        }
    }

    /** Null while the finalized head is still below the inclusion block. */
    private suspend fun isCanonicalOrNull(chainId: String, blockHash: String): Boolean? {
        val includedAt = rpcCalls.getBlockHeader(chainId, blockHash).number
        val finalized = rpcCalls.getFinalizedHead(chainId)
        if (rpcCalls.getBlockHeader(chainId, finalized).number < includedAt) return null

        return rpcCalls.getBlockHash(chainId, includedAt.toBigInteger()) == blockHash
    }
}
