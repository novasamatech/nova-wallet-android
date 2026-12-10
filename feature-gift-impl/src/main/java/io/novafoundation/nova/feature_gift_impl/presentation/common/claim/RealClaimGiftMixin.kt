package io.novafoundation.nova.feature_gift_impl.presentation.common.claim

import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.common.utils.mapFailure
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_gift_impl.domain.ClaimGiftInteractor
import io.novafoundation.nova.feature_gift_impl.domain.GiftAlreadyClaimed
import io.novafoundation.nova.feature_gift_impl.domain.GiftClaimInProgress
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_gift_impl.domain.GiftBalanceCannotCoverFee
import io.novafoundation.nova.feature_gift_impl.domain.models.ClaimableGift
import io.novafoundation.nova.feature_gift_impl.domain.models.GiftAmountWithFee
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class ClaimGiftMixinFactory(
    private val claimGiftInteractor: ClaimGiftInteractor,
    private val analyticsService: AnalyticsService
) {

    fun create(
        coroutineScope: CoroutineScope
    ): ClaimGiftMixin {
        return RealClaimGiftMixin(
            claimGiftInteractor,
            coroutineScope,
            analyticsService
        )
    }
}

class RealClaimGiftMixin(
    private val claimGiftInteractor: ClaimGiftInteractor,
    private val coroutineScope: CoroutineScope,
    private val analyticsService: AnalyticsService
) : ClaimGiftMixin {

    override val claimingInProgressFlow = MutableStateFlow(false)

    private val pending = MutableStateFlow(false)

    override val pendingSubmission = pending.asStateFlow()

    override suspend fun claimGift(
        gift: ClaimableGift,
        amountWithFee: GiftAmountWithFee,
        giftMetaAccount: MetaAccount,
        giftRecipient: MetaAccount
    ): Result<Unit> {
        if (pending.value) return Result.failure(ClaimGiftException.PendingSubmission())

        if (!claimingInProgressFlow.compareAndSet(expect = false, update = true)) {
            return Result.failure(ClaimGiftException.SubmissionInProgress())
        }

        val result = try {
            claimGiftInteractor.claimGift(
                claimableGift = gift,
                giftAmountWithFee = amountWithFee,
                giftMetaAccount = giftMetaAccount,
                giftRecipient = giftRecipient,
                coroutineScope = coroutineScope
            )
        } catch (cancelled: CancellationException) {
            claimingInProgressFlow.value = false
            throw cancelled
        }

        return result.mapFailure {
            if (it is EvmSubmissionException.Pending) pending.value = true
            claimingInProgressFlow.value = false

            when (it) {
                is GiftAlreadyClaimed -> ClaimGiftException.GiftAlreadyClaimed()
                is GiftClaimInProgress -> ClaimGiftException.SubmissionInProgress()
                is EvmSubmissionException.Pending -> {
                    analyticsService.track(AnalyticsEvent.GiftClaimPending)
                    ClaimGiftException.PendingSubmission()
                }

                is GiftBalanceCannotCoverFee -> {
                    analyticsService.track(AnalyticsEvent.GiftClaimBlockedByFee)
                    ClaimGiftException.InsufficientFeeBalance()
                }

                else -> ClaimGiftException.UnknownError(it)
            }
        }
    }
}
