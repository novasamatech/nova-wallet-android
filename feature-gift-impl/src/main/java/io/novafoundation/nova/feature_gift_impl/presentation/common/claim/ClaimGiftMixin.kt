package io.novafoundation.nova.feature_gift_impl.presentation.common.claim

import io.novafoundation.nova.feature_gift_impl.domain.GiftSubmission
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_gift_impl.domain.models.ClaimableGift
import io.novafoundation.nova.feature_gift_impl.domain.PreparedGiftClaim
import kotlinx.coroutines.flow.StateFlow

interface ClaimGiftMixin {

    val claimingInProgressFlow: StateFlow<Boolean>

    val pendingSubmission: StateFlow<Boolean>

    suspend fun claimGift(
        gift: ClaimableGift,
        prepared: PreparedGiftClaim,
        giftRecipient: MetaAccount
    ): Result<GiftSubmission<Unit>>
}

sealed class ClaimGiftException(cause: Throwable? = null) : Exception(cause) {
    class GiftAlreadyClaimed : ClaimGiftException()

    class InsufficientFeeBalance : ClaimGiftException()

    class PendingSubmission : ClaimGiftException()

    class SubmissionInProgress : ClaimGiftException()

    class UnknownError(throwable: Throwable) : ClaimGiftException(throwable)
}
