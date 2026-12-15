package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.feature_swap_impl.domain.history.SwapRecoveryAmounts
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapRecoveryOrigin
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapRecoveryStep
import io.novafoundation.nova.feature_swap_impl.data.exchanger.DepositBlockApi
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.realtime.RealtimeHistoryUpdate
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.sentXcmMessageId
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.ext.externalApi
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.ext.getAssetOrThrow
import io.novafoundation.nova.runtime.extrinsic.visitor.extrinsic.api.ExtrinsicWalk
import io.novafoundation.nova.runtime.extrinsic.visitor.extrinsic.api.walkToList
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.EventsRepository
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.ExtrinsicStatus
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.status
import io.novafoundation.nova.runtime.network.rpc.RpcCalls
import java.io.IOException
import java.math.BigInteger
import javax.inject.Inject

/** Reads finalized transaction and asset movement facts from their original chain. */
class SwapExecutionRecoverySource @Inject constructor(
    private val blockApi: DepositBlockApi,
    private val rpcCalls: RpcCalls,
    private val eventsRepository: EventsRepository,
    private val assetSourceRegistry: AssetSourceRegistry,
    private val chainRegistry: ChainRegistry,
    private val extrinsicWalk: ExtrinsicWalk,
) {

    @Throws(IOException::class, IllegalStateException::class)
    suspend fun findOrigin(step: SwapRecoveryStep): SwapRecoveryOrigin {
        val chain = chainRegistry.getChain(step.execution.chainId)
        val hash = step.execution.signedHash ?: return SwapRecoveryOrigin.Unknown
        val blockHash = findFinalizedBlock(chain = chain, step = step) ?: return SwapRecoveryOrigin.Unknown
        val extrinsic = eventsRepository.getExtrinsicWithEvents(chain.id, hash, blockHash) ?: return SwapRecoveryOrigin.Unknown
        return when (extrinsic.status()) {
            null -> SwapRecoveryOrigin.Unknown
            ExtrinsicStatus.FAILURE -> SwapRecoveryOrigin.Failed(blockHash = blockHash)
            ExtrinsicStatus.SUCCESS -> {
                val account = step.executingAccount ?: return SwapRecoveryOrigin.Unknown
                val visits = extrinsicWalk.walkToList(source = extrinsic, chainId = chain.id)
                    .filter { !it.hasRegisteredNode && it.origin.contentEquals(account) }
                when {
                    visits.isEmpty() -> SwapRecoveryOrigin.Unknown
                    visits.all { !it.success } -> SwapRecoveryOrigin.Failed(blockHash = blockHash)
                    visits.all { it.success } -> SwapRecoveryOrigin.Executed(blockHash = blockHash, messageId = sentXcmMessageId(extrinsic.events))
                    else -> SwapRecoveryOrigin.Unknown
                }
            }
        }
    }

    private suspend fun findFinalizedBlock(chain: Chain, step: SwapRecoveryStep): String? {
        val finalizedHash = rpcCalls.getFinalizedHead(chain.id)
        val finalizedNumber = rpcCalls.getBlockHeader(chain.id, finalizedHash).number.toBigInteger()
        val savedBlock = step.execution.blockHash
        if (savedBlock != null) {
            val number = rpcCalls.getBlockHeader(chain.id, savedBlock).number.toBigInteger()
            if (number <= finalizedNumber && rpcCalls.getBlockHash(chain.id, number) == savedBlock) return savedBlock
        }
        val indexer = chain.externalApi<Chain.ExternalApi.Transfers.Substrate>() ?: return null
        val account = step.executingAccount ?: return null
        val addresses = listOf(chain.addressOf(account))
        val request = DepositBlockApi.Request(DepositBlockApi.Variables(hash = checkNotNull(step.execution.signedHash), addresses = addresses))
        val indexed = blockApi.find(indexer.url, request).data.historyElements.nodes.firstOrNull() ?: return null
        val number = indexed.blockNumber.toBigInteger()
        return if (number <= finalizedNumber) rpcCalls.getBlockHash(chain.id, number) else null
    }

    @Throws(IOException::class, IllegalStateException::class)
    suspend fun findSwapAmounts(step: SwapRecoveryStep, blockHash: String): SwapRecoveryAmounts? {
        val chain = chainRegistry.getChain(step.execution.chainId)
        val account = step.executingAccount ?: return null
        val first = step.assetIn
        val last = step.assetOut
        val assetIn = chain.getAssetOrThrow(first.assetId)
        val assetOut = chain.getAssetOrThrow(last.assetId)
        val updates = assetSourceRegistry.sourceFor(assetIn).history.fetchOperationsForBalanceChange(chain, assetIn, blockHash, account)
        val swaps = updates.filter { it.txHash.equals(step.execution.signedHash, ignoreCase = true) && it.status == Operation.Status.COMPLETED }
            .mapNotNull { it.type as? RealtimeHistoryUpdate.Type.Swap }
            .filter { it.senderId.contentEquals(account) && it.receiverId.contentEquals(account) }
        val input = swaps.singleOrNull { it.amountIn.chainAsset.fullId == assetIn.fullId } ?: return null
        val output = swaps.singleOrNull { it.amountOut.chainAsset.fullId == assetOut.fullId } ?: return null
        val outputUpdates = assetSourceRegistry.sourceFor(assetOut).history.fetchOperationsForBalanceChange(chain, assetOut, blockHash, account)
        val transferredOut = outputUpdates.filter {
            it.txHash.equals(step.execution.signedHash, ignoreCase = true) && it.status == Operation.Status.COMPLETED
        }.mapNotNull { it.type as? RealtimeHistoryUpdate.Type.Transfer }
            .filter { it.chainAsset.fullId == assetOut.fullId && it.senderId.contentEquals(account) && !it.recipientId.contentEquals(account) }
            .fold(BigInteger.ZERO) { sum, transfer -> sum + transfer.amountInPlanks }
        return SwapRecoveryAmounts(spent = input.amountIn.amount, received = output.amountOut.amount, transferredOut = transferredOut)
    }
}
