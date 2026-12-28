package io.novafoundation.nova.feature_wallet_impl.data.mappers

import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal
import io.novafoundation.nova.core_db.model.operation.OperationLocal
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_account_api.domain.model.requireAddressIn
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransfer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.amountInPlanks

internal fun createAppOperation(
    hash: String,
    transfer: AssetTransfer,
    fee: SubmissionFee,
    trackEvm: Boolean,
    submittedAt: Long = System.currentTimeMillis()
): OperationLocal {
    val senderAddress = transfer.sender.requireAddressIn(transfer.originChain)

    return OperationLocal.manualTransfer(
        hash = hash,
        address = senderAddress,
        chainAssetId = transfer.originChainAsset.id,
        chainId = transfer.originChainAsset.chainId,
        amount = transfer.amountInPlanks,
        senderAddress = senderAddress,
        receiverAddress = transfer.recipient,
        fee = fee.displayAmount,
        status = OperationBaseLocal.Status.PENDING,
        source = OperationBaseLocal.Source.APP,
        operationId = if (trackEvm) "evm:${hash.lowercase()}" else hash,
        submittedAt = submittedAt
    )
}
