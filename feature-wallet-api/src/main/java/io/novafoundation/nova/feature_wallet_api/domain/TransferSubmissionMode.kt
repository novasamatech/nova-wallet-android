package io.novafoundation.nova.feature_wallet_api.domain

import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmissionCallbacks

sealed interface TransferSubmissionMode {

    data object Standard : TransferSubmissionMode

    /** The caller persists the signed hash before broadcast so it can recover the transfer. */
    class RecordedBeforeBroadcast(val callbacks: ExtrinsicSubmissionCallbacks) : TransferSubmissionMode
}
