package io.novafoundation.nova.feature_assets.presentation.common.analytics

import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.common.base.errors.SigningCancelledException
import java.io.IOException

fun Throwable.toSendFailureReason(): String {
    return when (this) {
        is SigningCancelledException -> "user_cancelled"
        is IOException -> "network_error"
        is EvmSubmissionException.Rejected -> "rejected"
        else -> "unknown"
    }
}

internal fun AnalyticsService.trackSendIssue(error: Throwable, asset: String, network: String, destinationNetwork: String?) {
    val event = if (error is EvmSubmissionException.Pending) {
        AnalyticsEvent.SendPending
    } else {
        AnalyticsEvent.SendFailed(
            asset = asset,
            network = network,
            reason = error.toSendFailureReason(),
            destinationNetwork = destinationNetwork
        )
    }
    track(event)
}
