package io.novafoundation.nova.feature_wallet_impl.data.network.blockchain.assets.transfers

import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EthereumTransactionExecution
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransactionService
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.intoOrigin
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.model.Fee
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransfer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransfers
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.TransactionExecution
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_impl.domain.evm.EvmTransferSubmission
import io.novafoundation.nova.runtime.ethereum.transaction.builder.EvmTransactionBuilder
import java.math.BigInteger
import kotlinx.coroutines.CoroutineScope

abstract class EvmAssetTransfers(
    private val evmTransactionService: EvmTransactionService,
    private val trackedSubmission: EvmTransferSubmission,
    private val fallbackGasLimit: BigInteger,
) : AssetTransfers {

    protected abstract fun EvmTransactionBuilder.buildTransfer(transfer: AssetTransfer)

    override suspend fun calculateFee(transfer: AssetTransfer, coroutineScope: CoroutineScope): Fee {
        return evmTransactionService.calculateFee(transfer.originChain.id, transfer.sender.intoOrigin(), fallbackGasLimit) {
            buildTransfer(transfer)
        }
    }

    override suspend fun performTransfer(transfer: WeightedAssetTransfer, coroutineScope: CoroutineScope): Result<ExtrinsicSubmission> {
        return submit(transfer, recordHistory = true)
    }

    override suspend fun performTransferAndAwaitExecution(
        transfer: WeightedAssetTransfer,
        coroutineScope: CoroutineScope,
        recordEvmHistory: Boolean
    ): Result<TransactionExecution> {
        val submission = submit(transfer, recordEvmHistory).getOrElse { return Result.failure(it) }
        return trackedSubmission.awaitInclusion(transfer.originChain, submission.hash).map { inclusion ->
            TransactionExecution.Ethereum(EthereumTransactionExecution(submission.hash, inclusion.blockHash, submission.submissionHierarchy))
        }
    }

    private suspend fun submit(transfer: WeightedAssetTransfer, recordHistory: Boolean): Result<ExtrinsicSubmission> {
        val signed = evmTransactionService.signTransaction(
            chainId = transfer.originChain.id,
            presetFee = transfer.fee.submissionFee,
            origin = transfer.sender.intoOrigin(),
            fallbackGasLimit = fallbackGasLimit
        ) {
            buildTransfer(transfer)
        }.getOrElse { return Result.failure(it) }

        return trackedSubmission.submit(signed, transfer, recordHistory)
    }
}
