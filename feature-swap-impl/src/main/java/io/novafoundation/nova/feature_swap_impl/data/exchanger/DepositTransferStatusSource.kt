package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.realtime.RealtimeHistoryUpdate
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation
import io.novafoundation.nova.feature_wallet_api.domain.model.planksFromAmount
import io.novafoundation.nova.runtime.ext.accountIdOf
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.ext.externalApi
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.ext.getAssetOrThrow
import io.novafoundation.nova.runtime.ext.legacyAddressOfOrNull
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.network.rpc.RpcCalls
import javax.inject.Inject

class DepositTransferStatusSource @Inject constructor(
    private val blockApi: DepositBlockApi,
    private val chainRegistry: ChainRegistry,
    private val rpcCalls: RpcCalls,
    private val assetSourceRegistry: AssetSourceRegistry,
) {

    suspend fun findFinalizedStatus(order: ExternalSwapExecution, signedHash: String): Operation.Status? {
        val chain = chainRegistry.getChain(order.payAsset.chainId)
        val indexer = chain.externalApi<Chain.ExternalApi.Transfers.Substrate>() ?: return null
        val destination = order.depositAddress ?: return null
        val sender = chain.accountIdOf(order.refundAddress)
        val recipient = chain.accountIdOf(destination)
        val signer = order.signingAddress?.let(chain::accountIdOf)
        val addresses = listOfNotNull(sender, recipient, signer).flatMap { accountId ->
            listOfNotNull(chain.addressOf(accountId), chain.legacyAddressOfOrNull(accountId))
        }.distinct()
        val request = DepositBlockApi.Request(DepositBlockApi.Variables(signedHash, addresses))
        val indexedBlock = blockApi.find(indexer.url, request).data.historyElements.nodes.firstOrNull() ?: return null

        val finalizedHead = rpcCalls.getFinalizedHead(chain.id)
        if (indexedBlock.blockNumber > rpcCalls.getBlockHeader(chain.id, finalizedHead).number) return null

        val blockHash = rpcCalls.getBlockHash(chain.id, indexedBlock.blockNumber.toBigInteger())
        val asset = chain.getAssetOrThrow(order.payAsset.assetId)
        val history = assetSourceRegistry.sourceFor(asset).history
        val operations = history.fetchOperationsForBalanceChange(chain, asset, blockHash, sender)
        val deposit = operations.firstOrNull { update ->
            if (!signedHash.equals(update.txHash, ignoreCase = true)) return@firstOrNull false
            when (val type = update.type) {
                is RealtimeHistoryUpdate.Type.Swap -> false
                is RealtimeHistoryUpdate.Type.Transfer ->
                    type.chainAsset.fullId == order.payAsset &&
                        type.senderId.contentEquals(sender) && type.recipientId.contentEquals(recipient) &&
                        type.amountInPlanks == asset.planksFromAmount(order.payAmount)
            }
        }
        return deposit?.status
    }
}
