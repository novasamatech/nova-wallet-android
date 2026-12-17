package io.novafoundation.nova.feature_wallet_api.domain

import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmissionCallbacks

/** Both callbacks run inside the wallet's Room transaction. Only write to the same database here. */
interface EvmSubmissionCallbacks : ExtrinsicSubmissionCallbacks {

    /** A definitive node rejection can release the reservation only together with this write. */
    suspend fun onRejected(submission: ExtrinsicSubmission.Evm)
}
