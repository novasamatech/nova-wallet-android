package io.novafoundation.nova.feature_wallet_api.domain

import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.TransactionExecution
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import kotlinx.coroutines.CoroutineScope

enum class TransferPurpose {
    STANDARD,
    GIFT_FUNDING,
    GIFT_SPEND
}

interface SendUseCase {

    suspend fun performOnChainTransfer(
        transfer: WeightedAssetTransfer,
        fee: SubmissionFee,
        coroutineScope: CoroutineScope,
        submissionMode: TransferSubmissionMode = TransferSubmissionMode.Standard,
    ): Result<ExtrinsicSubmission>

    suspend fun performOnChainTransferAndAwaitExecution(
        transfer: WeightedAssetTransfer,
        fee: SubmissionFee,
        coroutineScope: CoroutineScope,
        purpose: TransferPurpose = TransferPurpose.STANDARD
    ): Result<TransactionExecution>

    suspend fun awaitEvmSubmission(chain: Chain, hash: String): Result<Unit>
}
