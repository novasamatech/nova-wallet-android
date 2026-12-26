package io.novafoundation.nova.feature_wallet_api.data.network.crosschain

import java.io.IOException
import io.novafoundation.nova.feature_account_api.data.extrinsic.execution.ExtrinsicExecutionResult
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmissionCallbacks
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicService
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.model.Fee
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransferBase
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.feature_wallet_api.domain.model.xcm.CrossChainTransferConfiguration
import io.novafoundation.nova.feature_wallet_api.domain.model.xcm.dynamic.DynamicCrossChainTransferFeatures
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import kotlin.time.Duration

interface CrossChainTransactor {

    context(ExtrinsicService)
    suspend fun estimateOriginFee(
        configuration: CrossChainTransferConfiguration,
        transfer: AssetTransferBase
    ): Fee

    context(ExtrinsicService)
    suspend fun performTransfer(
        configuration: CrossChainTransferConfiguration,
        transfer: AssetTransferBase,
        crossChainFee: Balance,
        submissionCallbacks: ExtrinsicSubmissionCallbacks? = null,
    ): Result<ExtrinsicSubmission>

    /** Waits for the origin only. With a delayed signer the transfer itself is executed later by another extrinsic. */
    context(ExtrinsicService)
    suspend fun performTransferAwaitingOrigin(
        configuration: CrossChainTransferConfiguration,
        transfer: AssetTransferBase,
        submissionCallbacks: ExtrinsicSubmissionCallbacks?,
    ): Result<ExtrinsicExecutionResult>

    suspend fun requiredRemainingAmountAfterTransfer(configuration: CrossChainTransferConfiguration): Balance

    /**
     * @return result of actual received balance on destination
     */
    context(ExtrinsicService)
    suspend fun performAndTrackTransfer(
        configuration: CrossChainTransferConfiguration,
        transfer: AssetTransferBase,
        onOriginExecuted: suspend (ExtrinsicExecutionResult) -> Unit = {},
        submissionCallbacks: ExtrinsicSubmissionCallbacks? = null,
        onTracking: suspend (CrossChainTransferTracking) -> Unit = {},
    ): Result<Balance>

    @Throws(IllegalArgumentException::class, IllegalStateException::class, IOException::class)
    suspend fun findArrival(
        transfer: AssetTransferBase,
        tracking: CrossChainTransferTracking,
        onTracking: suspend (CrossChainTransferTracking) -> Unit = {},
    ): CrossChainTransferArrival?

    suspend fun supportsXcmExecute(
        originChainId: ChainId,
        features: DynamicCrossChainTransferFeatures
    ): Boolean

    suspend fun estimateMaximumExecutionTime(configuration: CrossChainTransferConfiguration): Duration
}
