package io.novafoundation.nova.feature_swap_impl.data.repository

import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal
import io.novafoundation.nova.core_db.model.operation.OperationLocal
import io.novafoundation.nova.core_db.model.operation.SwapTypeLocal
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.requireAddressIn
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_api.domain.model.estimatedAmountIn
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.ext.commissionAsset
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.ext.localId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import javax.inject.Inject

class SwapTransactionHistoryMapper @Inject constructor(
    private val chainRegistry: ChainRegistry,
    private val accountRepository: AccountRepository,
) {

    suspend fun pendingOperations(
        metaAccountId: Long,
        segment: SwapFee.SwapSegment,
        limit: SwapLimit,
        submission: ExtrinsicSubmission,
    ): List<OperationLocal> {
        if (submission.callExecutionType == CallExecutionType.DELAYED) return emptyList()
        val assetIn = segment.operation.assetIn
        val assetOut = segment.operation.assetOut
        val chain = chainRegistry.getChain(assetIn.chainId)
        val originAddress = chain.addressOf(submission.submissionOrigin.executingAccount)
        val fee = segment.fee.submissionFee
        if (assetIn.chainId != assetOut.chainId) {
            val destinationChain = chainRegistry.getChain(assetOut.chainId)
            val wallet = accountRepository.getMetaAccount(metaAccountId)
            val recipient = wallet.requireAddressIn(destinationChain)
            val transfer = OperationLocal.manualTransfer(
                hash = submission.hash,
                address = originAddress,
                chainId = chain.id,
                chainAssetId = assetIn.assetId,
                amount = limit.estimatedAmountIn,
                senderAddress = originAddress,
                receiverAddress = recipient,
                fee = fee.amount.takeIf { fee.asset.fullId == chain.commissionAsset.fullId },
                status = OperationBaseLocal.Status.PENDING,
                source = OperationBaseLocal.Source.APP,
            )
            return listOf(transfer)
        }
        return listOf(assetIn, assetOut).distinct().map { displayedAsset ->
            OperationLocal.manualSwap(
                hash = submission.hash,
                originAddress = originAddress,
                assetId = displayedAsset.toLocalId(),
                fee = SwapTypeLocal.AssetWithAmount(fee.asset.localId, fee.amount),
                amountIn = SwapTypeLocal.AssetWithAmount(assetIn.toLocalId(), limit.estimatedAmountIn),
                amountOut = SwapTypeLocal.AssetWithAmount(assetOut.toLocalId(), segment.netFlow.amountOut),
                status = OperationBaseLocal.Status.PENDING,
                source = OperationBaseLocal.Source.APP,
            )
        }
    }

    private fun FullChainAssetId.toLocalId() = AssetAndChainId(chainId, assetId)
}
