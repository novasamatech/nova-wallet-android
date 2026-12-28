package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.feature_swap_impl.data.exchanger.DepositBlockApi
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.runtime.ext.accountIdOf
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.ext.externalApi
import io.novafoundation.nova.runtime.ext.legacyAddressOfOrNull
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.network.rpc.RpcCalls
import io.novasama.substrate_sdk_android.runtime.AccountId
import java.io.IOException
import javax.inject.Inject

/** The indexer supplies a height only. The finalized chain determines the block to inspect. */
class SwapTransactionBlockSource @Inject constructor(
    private val blockApi: DepositBlockApi,
    private val rpcCalls: RpcCalls,
) {

    @Throws(IOException::class)
    suspend fun findOrigin(chain: Chain, hash: String, savedBlock: String?, account: AccountId?): String? {
        if (savedBlock != null && isFinalized(chain, savedBlock)) return savedBlock

        if (account == null) return null
        return findIndexedBlock(chain, hash, listOf(chain.addressOf(account)))
    }

    @Throws(IOException::class)
    suspend fun findDeposit(chain: Chain, order: ExternalSwapExecution, signedHash: String): String? {
        val destination = order.depositAddress ?: return null
        val addresses = listOfNotNull(order.refundAddress, destination, order.signingAddress).flatMap { address ->
            val accountId = chain.accountIdOf(address)
            listOfNotNull(chain.addressOf(accountId), chain.legacyAddressOfOrNull(accountId))
        }.distinct()
        return findIndexedBlock(chain, signedHash, addresses)
    }

    @Throws(IOException::class)
    suspend fun isFinalized(chain: Chain, blockHash: String): Boolean {
        val height = rpcCalls.getBlockHeader(chain.id, blockHash).number
        return canonicalBlock(chain, height) == blockHash
    }

    @Throws(IOException::class)
    private suspend fun findIndexedBlock(chain: Chain, hash: String, addresses: List<String>): String? {
        val indexer = chain.externalApi<Chain.ExternalApi.Transfers.Substrate>() ?: return null
        val variables = DepositBlockApi.Variables(hash = hash, addresses = addresses)
        val response = blockApi.find(indexer.url, DepositBlockApi.Request(variables))
        val height = response.data.historyElements.nodes.firstOrNull()?.blockNumber ?: return null
        return canonicalBlock(chain, height)
    }

    @Throws(IOException::class)
    private suspend fun canonicalBlock(chain: Chain, height: Int): String? {
        val head = rpcCalls.getFinalizedHead(chain.id)
        if (height < 0 || height > rpcCalls.getBlockHeader(chain.id, head).number) return null

        return rpcCalls.getBlockHash(chain.id, height.toBigInteger())
    }
}
