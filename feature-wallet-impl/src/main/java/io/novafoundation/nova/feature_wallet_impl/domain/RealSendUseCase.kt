package io.novafoundation.nova.feature_wallet_impl.domain

import io.novafoundation.nova.feature_wallet_api.domain.TransferPurpose
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.feature_wallet_impl.domain.evm.EvmTransferSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_account_api.data.signer.isImmediate
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransfer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.TransactionExecution
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.isCrossChain
import io.novafoundation.nova.feature_wallet_api.domain.SendUseCase
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.WalletRepository
import java.security.InvalidParameterException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class RealSendUseCase(
    private val walletRepository: WalletRepository,
    private val assetSourceRegistry: AssetSourceRegistry,
    private val evmTransferSubmission: EvmTransferSubmission
) : SendUseCase {

    override suspend fun performOnChainTransfer(
        transfer: WeightedAssetTransfer,
        fee: SubmissionFee,
        coroutineScope: CoroutineScope
    ): Result<ExtrinsicSubmission> = withContext(Dispatchers.Default) {
        if (transfer.isCrossChain) throw InvalidParameterException("Cross chain transfers are not supported")
        getAssetTransfers(transfer).performTransfer(transfer, coroutineScope)
            .onSuccess { submission ->
                // EVM transfers register history at the broadcast boundary.
                if (submission is ExtrinsicSubmission.Substrate && submission.callExecutionType.isImmediate()) {
                    // Insert used fee regardless of who paid it
                    walletRepository.insertPendingTransfer(submission.hash, transfer, fee)
                }
            }
    }

    override suspend fun performOnChainTransferAndAwaitExecution(
        transfer: WeightedAssetTransfer,
        fee: SubmissionFee,
        coroutineScope: CoroutineScope,
        purpose: TransferPurpose
    ): Result<TransactionExecution> = withContext(Dispatchers.Default) {
        if (transfer.isCrossChain) throw InvalidParameterException("Cross chain transfers are not supported")
        getAssetTransfers(transfer).performTransferAndAwaitExecution(transfer, coroutineScope, purpose)
    }

    override suspend fun awaitEvmSubmission(chain: Chain, hash: String): Result<Unit> {
        return evmTransferSubmission.awaitInclusion(chain, hash).map {}
    }

    private fun getAssetTransfers(transfer: AssetTransfer) = assetSourceRegistry.sourceFor(transfer.originChainAsset).transfers
}
