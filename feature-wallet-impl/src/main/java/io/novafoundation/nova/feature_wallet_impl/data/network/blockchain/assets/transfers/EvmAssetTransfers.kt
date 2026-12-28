package io.novafoundation.nova.feature_wallet_impl.data.network.blockchain.assets.transfers

import io.novafoundation.nova.common.utils.rethrowIfCancelled
import io.novafoundation.nova.feature_wallet_api.domain.TransferPurpose
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EthereumTransactionExecution
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransactionService
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.intoOrigin
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmissionCallbacks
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
        return estimateFee(transfer, fallbackGasLimit)
    }

    override suspend fun calculateFeeForSubmission(transfer: AssetTransfer, coroutineScope: CoroutineScope): Fee {
        return estimateFee(transfer, fallbackGasLimit = null)
    }

    private suspend fun estimateFee(transfer: AssetTransfer, fallbackGasLimit: BigInteger?): Fee {
        return evmTransactionService.calculateFee(
            chainId = transfer.originChain.id,
            origin = transfer.sender.intoOrigin(),
            fallbackGasLimit = fallbackGasLimit
        ) {
            buildTransfer(transfer)
        }
    }

    override suspend fun performTransfer(transfer: WeightedAssetTransfer, coroutineScope: CoroutineScope): Result<ExtrinsicSubmission> {
        return performTransfer(transfer, coroutineScope, submissionCallbacks = null)
    }

    override suspend fun performTransfer(
        transfer: WeightedAssetTransfer,
        coroutineScope: CoroutineScope,
        submissionCallbacks: ExtrinsicSubmissionCallbacks?,
    ): Result<ExtrinsicSubmission> {
        return submit(transfer, TransferPurpose.STANDARD, submissionCallbacks)
    }

    override suspend fun performTransferAndAwaitExecution(
        transfer: WeightedAssetTransfer,
        coroutineScope: CoroutineScope,
        purpose: TransferPurpose
    ): Result<TransactionExecution> {
        val submission = submit(transfer, purpose).getOrElse { return Result.failure(it) }
        return trackedSubmission.awaitInclusion(transfer.originChain, submission.hash).map { inclusion ->
            TransactionExecution.Ethereum(EthereumTransactionExecution(submission.hash, inclusion.blockHash, submission.submissionHierarchy))
        }
    }

    private suspend fun submit(
        transfer: WeightedAssetTransfer,
        purpose: TransferPurpose,
        submissionCallbacks: ExtrinsicSubmissionCallbacks? = null,
    ): Result<ExtrinsicSubmission> {
        val signed = evmTransactionService.signTransaction(
            chainId = transfer.originChain.id,
            presetFee = transfer.fee.submissionFee,
            origin = transfer.sender.intoOrigin(),
            fallbackGasLimit = fallbackGasLimit
        ) {
            buildTransfer(transfer)
        }.getOrElse { failure ->
            failure.rethrowIfCancelled()
            return Result.failure(failure)
        }

        return trackedSubmission.submit(signed, transfer, purpose, submissionCallbacks)
    }
}
