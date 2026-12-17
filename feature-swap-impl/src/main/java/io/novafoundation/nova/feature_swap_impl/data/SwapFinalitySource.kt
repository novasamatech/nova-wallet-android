package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.runtime.network.rpc.RpcCalls
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

class SwapFinalitySource @Inject constructor(private val rpcCalls: RpcCalls) {

    @Throws(IOException::class)
    suspend fun awaitFinalized(chainId: String, blockHash: String) {
        val includedAt = rpcCalls.getBlockHeader(chainId, blockHash).number
        val finalized = withTimeoutOrNull(120.seconds) {
            while (true) {
                val finalized = rpcCalls.getFinalizedHead(chainId)
                if (rpcCalls.getBlockHeader(chainId, finalized).number >= includedAt) {
                    if (rpcCalls.getBlockHash(chainId, includedAt.toBigInteger()) != blockHash) throw IOException("The swap inclusion was reorganized")
                    return@withTimeoutOrNull Unit
                }
                delay(3.seconds)
            }
        }
        if (finalized == null) throw IOException("The swap block has not finalized yet")
    }
}
