package io.novafoundation.nova.feature_wallet_impl.data.network.blockchain.assets.history

import io.novafoundation.nova.common.di.scope.FeatureScope
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.core.ethereum.OpStackReceipt
import io.novafoundation.nova.runtime.ext.ChainIds
import io.novafoundation.nova.runtime.ext.usesOpStackFees
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.getCallEthereumApiOrThrow
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.math.BigInteger
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

private const val CACHE_SIZE = 256
private const val BATCH_SIZE = 20

private const val BASE_JOVIAN_TIMESTAMP = 1_764_691_201L
private const val BASE_SEPOLIA_JOVIAN_TIMESTAMP = 1_763_568_001L

@FeatureScope
class OpStackHistoryFees @Inject constructor(
    private val chainRegistry: ChainRegistry
) {

    private val fees = LinkedHashMap<Pair<String, String>, BigInteger>(CACHE_SIZE, 0.75f, true)

    private val mutex = Mutex()

    suspend fun getFees(chain: Chain, timestamps: Map<String, Long>): Map<String, BigInteger> {
        if (!chain.usesOpStackFees || timestamps.isEmpty()) return emptyMap()

        val result = mutableMapOf<String, BigInteger>()
        withTimeoutOrNull(5.seconds) {
            mutex.withLock {
                val missing = timestamps.keys.filter { hash ->
                    val cached = fees[chain.id to hash]
                    if (cached != null) result[hash] = cached
                    cached == null
                }
                for (chunk in missing.chunked(BATCH_SIZE)) {
                    val fetched = runCatchingCancellable { fetchFees(chain, chunk, timestamps) }.getOrNull() ?: continue
                    for ((hash, fee) in fetched) {
                        result[hash] = fee
                        fees[chain.id to hash] = fee
                        if (fees.size > CACHE_SIZE) fees.remove(fees.keys.first())
                    }
                }
            }
        }
        return result
    }

    private suspend fun fetchFees(chain: Chain, hashes: List<String>, timestamps: Map<String, Long>): Map<String, BigInteger> {
        val jovianStart = if (chain.id == ChainIds.BASE) BASE_JOVIAN_TIMESTAMP else BASE_SEPOLIA_JOVIAN_TIMESTAMP
        val api = chainRegistry.getCallEthereumApiOrThrow(chain.id)
        val batch = api.newBatch()
        val requests = hashes.associateBy { hash ->
            val request = api.opStackReceipt(hash)
            batch.add(request)
            request.id
        }
        val responses = batch.sendAsync().await().responses
        return buildMap {
            for (response in responses) {
                val hash = requests[response.id] ?: continue
                val receipt = (response as? OpStackReceipt.RpcResponse)?.result ?: continue
                if (!receipt.transactionHash.equals(hash, ignoreCase = true) || receipt.blockHash.isNullOrEmpty()) continue
                val fee = runCatching { receipt.totalFee(jovian = timestamps.getValue(hash) >= jovianStart) }.getOrNull() ?: continue
                put(hash, fee)
            }
        }
    }
}
