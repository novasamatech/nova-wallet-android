package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.feature_swap_impl.data.SwapTransactionBlockSource
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.realtime.RealtimeHistoryUpdate
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation
import io.novafoundation.nova.feature_wallet_api.domain.model.planksFromAmount
import io.novafoundation.nova.runtime.ext.accountIdOf
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.ext.getAssetOrThrow
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import java.io.IOException
import javax.inject.Inject

class DepositTransferStatusSource @Inject constructor(
    private val blockSource: SwapTransactionBlockSource,
    private val chainRegistry: ChainRegistry,
    private val assetSourceRegistry: AssetSourceRegistry,
) {

    @Throws(IOException::class)
    suspend fun findFinalizedStatus(order: ExternalSwapExecution, signedHash: String): Operation.Status? {
        val chain = chainRegistry.getChain(order.payAsset.chainId)
        val destination = order.depositAddress ?: return null
        val sender = chain.accountIdOf(order.refundAddress)
        val recipient = chain.accountIdOf(destination)
        val blockHash = blockSource.findDeposit(chain, order, signedHash) ?: return null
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
