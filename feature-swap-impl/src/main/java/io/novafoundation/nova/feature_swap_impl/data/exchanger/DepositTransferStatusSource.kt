package io.novafoundation.nova.feature_swap_impl.data.exchanger

import android.util.Log
import io.novafoundation.nova.common.utils.isNonPositive
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.core.ethereum.Web3Api
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.feature_swap_impl.data.SwapTransactionBlockSource
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.realtime.RealtimeHistoryUpdate
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.usesEvmTransfers
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.WalletRepository
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.feature_wallet_api.domain.model.planksFromAmount
import io.novafoundation.nova.runtime.ethereum.contract.erc20.Erc20Queries
import io.novafoundation.nova.runtime.ethereum.requireRpcResult
import io.novafoundation.nova.runtime.ethereum.sendSuspend
import io.novafoundation.nova.runtime.ext.accountIdOf
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.ext.getAssetOrThrow
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.runtime.multiNetwork.getCallEthereumApi
import java.io.IOException
import java.math.BigInteger
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.withTimeoutOrNull
import org.web3j.abi.TypeEncoder
import org.web3j.abi.datatypes.Address
import org.web3j.abi.datatypes.generated.Uint256
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.methods.response.TransactionReceipt

class DepositTransferStatusSource @Inject constructor(
    private val blockSource: SwapTransactionBlockSource,
    private val chainRegistry: ChainRegistry,
    private val assetSourceRegistry: AssetSourceRegistry,
    private val walletRepository: WalletRepository,
) {

    @Throws(IOException::class)
    suspend fun findStatus(order: ExternalSwapExecution, signedHash: String): Operation.Status? {
        val chain = chainRegistry.getChain(order.payAsset.chainId)
        val destination = order.depositAddress ?: return null
        val asset = chain.getAssetOrThrow(order.payAsset.assetId)
        if (asset.usesEvmTransfers()) return evmStatus(order, asset, destination, signedHash)

        val sender = chain.accountIdOf(order.refundAddress)
        val recipient = chain.accountIdOf(destination)
        val blockHash = blockSource.findDeposit(chain, order, signedHash) ?: return null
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

    private suspend fun evmStatus(order: ExternalSwapExecution, asset: Chain.Asset, destination: String, signedHash: String): Operation.Status? {
        if (order.signedHash != signedHash || !order.refundAddress.equals(order.signingAddress, ignoreCase = true)) return null
        val outcome = when (val resolved = walletRepository.resolvedEvmSubmission(asset.chainId, signedHash)) {
            is EvmTransferOutcome.Included -> resolved
            EvmTransferOutcome.Dropped -> {
                val nonce = walletRepository.resolvedEvmNonce(asset.chainId, signedHash) ?: return null
                return failedWhen(asset.chainId) { api -> api.hasFinalizedReplacement(order.refundAddress, nonce, signedHash) }
            }
            null -> return null
        }
        if (!outcome.successful) return failedWhen(asset.chainId) { api -> api.hasFinalizedRevert(signedHash) }
        val blockHash = outcome.blockHash?.takeIf(String::isNotBlank) ?: return null

        // Only an uncertain handoff can advance to submitted. The provider owns the exchange result.
        if (order.depositState == ExternalSwapExecution.DepositState.Submitted) return null
        val amount = asset.planksFromAmount(order.payAmount)
        if (amount.isNonPositive || asset.amountFromPlanks(amount).compareTo(order.payAmount) != 0) return null
        val deposit = EvmDeposit(
            hash = signedHash,
            blockHash = blockHash,
            sender = order.refundAddress,
            recipient = destination,
            amount = amount,
        )
        val matches = verifyOnChain(asset.chainId) { api -> deposit.matches(api, asset.type) }
        return Operation.Status.COMPLETED.takeIf { matches }
    }

    private suspend fun failedWhen(chainId: ChainId, isFailed: suspend (Web3Api) -> Boolean): Operation.Status? {
        return Operation.Status.FAILED.takeIf { verifyOnChain(chainId, isFailed) }
    }

    /** An unavailable node proves nothing, so the deposit stays unsettled until the next check. */
    private suspend fun verifyOnChain(chainId: ChainId, check: suspend (Web3Api) -> Boolean): Boolean {
        return runCatchingCancellable {
            withTimeoutOrNull(5.seconds) {
                val api = chainRegistry.getCallEthereumApi(chainId) ?: return@withTimeoutOrNull false
                check(api)
            } ?: false
        }.getOrElse { failure ->
            Log.w("Swaps", "Could not verify EVM deposit (${failure.javaClass.simpleName})")
            false
        }
    }

    // A reorganization can include the same signed deposit again with another result until its block is final.
    private suspend fun Web3Api.hasFinalizedRevert(hash: String): Boolean {
        val finalized = ethGetBlockByNumber(DefaultBlockParameterName.FINALIZED, false).sendSuspend().requireRpcResult().block ?: return false
        val receipt = depositReceipt(hash) ?: return false
        return receipt.status != null && !receipt.isStatusOK && receipt.blockNumber <= finalized.number
    }

    // Until another transaction with this nonce is final, a reorganization can still include the deposit.
    private suspend fun Web3Api.hasFinalizedReplacement(sender: String, nonce: BigInteger, hash: String): Boolean {
        val finalized = ethGetTransactionCount(sender, DefaultBlockParameterName.FINALIZED).sendSuspend().requireRpcResult().transactionCount
        return finalized > nonce && depositReceipt(hash) == null
    }

    private suspend fun Web3Api.depositReceipt(hash: String): TransactionReceipt? {
        val receipt = ethGetTransactionReceipt(hash).sendSuspend().requireRpcResult().result ?: return null
        check(hash.equals(receipt.transactionHash, ignoreCase = true)) { "Unexpected receipt for the deposit" }
        return receipt
    }

    private class EvmDeposit(
        val hash: String,
        val blockHash: String,
        val sender: String,
        val recipient: String,
        val amount: BigInteger,
    ) {

        suspend fun matches(api: Web3Api, type: Chain.Asset.Type): Boolean {
            return when (type) {
                Chain.Asset.Type.EvmNative -> {
                    val tx = api.ethGetTransactionByHash(hash).sendSuspend().requireRpcResult().result ?: return false
                    hash.equals(tx.hash, ignoreCase = true) && blockHash.equals(tx.blockHash, ignoreCase = true) &&
                        sender.equals(tx.from, ignoreCase = true) && recipient.equals(tx.to, ignoreCase = true) &&
                        tx.input == "0x" && tx.value == amount
                }
                is Chain.Asset.Type.EvmErc20 -> matchesTokenTransfer(api, type.contractAddress)
                else -> false
            }
        }

        private suspend fun matchesTokenTransfer(api: Web3Api, contract: String): Boolean {
            val receipt = api.ethGetTransactionReceipt(hash).sendSuspend().requireRpcResult().result ?: return false
            if (!hash.equals(receipt.transactionHash, ignoreCase = true) || !blockHash.equals(receipt.blockHash, ignoreCase = true)) return false
            if (!sender.equals(receipt.from, ignoreCase = true) || !contract.equals(receipt.to, ignoreCase = true)) return false
            if (receipt.status == null || !receipt.isStatusOK) return false

            // A successful EVM call can return false without moving any tokens.
            val signature = Erc20Queries.transferEventSignature()
            val from = "0x" + TypeEncoder.encode(Address(sender))
            val to = "0x" + TypeEncoder.encode(Address(recipient))
            val value = "0x" + TypeEncoder.encode(Uint256(amount))
            return receipt.logs.orEmpty().any { log ->
                val topics = log.topics.orEmpty()
                !log.isRemoved && contract.equals(log.address, ignoreCase = true) &&
                    hash.equals(log.transactionHash, ignoreCase = true) && blockHash.equals(log.blockHash, ignoreCase = true) &&
                    topics.size == 3 && signature.equals(topics[0], ignoreCase = true) &&
                    from.equals(topics[1], ignoreCase = true) && to.equals(topics[2], ignoreCase = true) &&
                    value.equals(log.data, ignoreCase = true)
            }
        }
    }
}
