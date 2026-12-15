package io.novafoundation.nova.feature_swap_api.domain.model

import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainTransferTracking
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.execution.ExtrinsicExecutionResult

interface SwapExecutionObserver {

    @Throws(IllegalStateException::class)
    suspend fun start(segmentIndex: Int, segment: SwapFee.SwapSegment, limit: SwapLimit): Segment

    interface Segment {

        @Throws(IllegalStateException::class)
        suspend fun beforeBroadcast(submission: ExtrinsicSubmission)

        @Throws(IllegalStateException::class, java.io.IOException::class)
        suspend fun executed(result: ExtrinsicExecutionResult)

        @Throws(IllegalStateException::class)
        suspend fun crossChainTracking(tracking: CrossChainTransferTracking) = Unit

        @Throws(IllegalStateException::class)
        suspend fun completed(correction: SwapExecutionCorrection)

        @Throws(IllegalStateException::class)
        suspend fun interrupted()
    }
}
