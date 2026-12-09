package io.novafoundation.nova.feature_wallet_impl.domain

import android.util.Log
import io.novafoundation.nova.common.utils.LOG_TAG
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_account_api.data.signer.isImmediate
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransfer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.TransactionExecution
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.isCrossChain
import io.novafoundation.nova.feature_wallet_api.domain.SendUseCase
import io.novafoundation.nova.feature_wallet_api.domain.TransferSubmissionMode
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.WalletRepository
import java.security.InvalidParameterException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class RealSendUseCase(
    private val walletRepository: WalletRepository,
    private val assetSourceRegistry: AssetSourceRegistry
) : SendUseCase {

    override suspend fun performOnChainTransfer(
        transfer: WeightedAssetTransfer,
        fee: SubmissionFee,
        coroutineScope: CoroutineScope,
        submissionMode: TransferSubmissionMode,
    ): Result<ExtrinsicSubmission> = withContext(Dispatchers.Default) {
        if (transfer.isCrossChain) throw InvalidParameterException("Cross chain transfers are not supported")
        val callbacks = when (submissionMode) {
            TransferSubmissionMode.Standard -> null
            is TransferSubmissionMode.RecordedBeforeBroadcast -> submissionMode.callbacks
        }
        val result = getAssetTransfers(transfer).performTransfer(transfer, coroutineScope, callbacks)
        result.onSuccess { submission ->
            if (!submission.callExecutionType.isImmediate()) return@onSuccess

            try {
                walletRepository.insertPendingTransfer(submission.hash, transfer, fee)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                when (submissionMode) {
                    TransferSubmissionMode.Standard -> throw failure
                    is TransferSubmissionMode.RecordedBeforeBroadcast -> {
                        Log.w(LOG_TAG, "Could not save the pending wallet history entry for a submitted transfer")
                    }
                }
            }
        }
    }

    override suspend fun performOnChainTransferAndAwaitExecution(
        transfer: WeightedAssetTransfer,
        fee: SubmissionFee,
        coroutineScope: CoroutineScope
    ): Result<TransactionExecution> = withContext(Dispatchers.Default) {
        if (transfer.isCrossChain) throw InvalidParameterException("Cross chain transfers are not supported")
        getAssetTransfers(transfer).performTransferAndAwaitExecution(transfer, coroutineScope)
    }

    private fun getAssetTransfers(transfer: AssetTransfer) = assetSourceRegistry.sourceFor(transfer.originChainAsset).transfers
}
