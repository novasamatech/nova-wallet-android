package io.novafoundation.nova.feature_gift_impl.presentation.common.claim

import io.novafoundation.nova.feature_gift_impl.domain.GiftSubmission
import io.novafoundation.nova.common.utils.mapFailure
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_gift_impl.domain.ClaimGiftInteractor
import io.novafoundation.nova.feature_gift_impl.domain.GiftAlreadyClaimed
import io.novafoundation.nova.feature_gift_impl.domain.GiftClaimInProgress
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_gift_impl.domain.GiftBalanceCannotCoverFee
import io.novafoundation.nova.feature_gift_impl.domain.models.ClaimableGift
import io.novafoundation.nova.feature_gift_impl.domain.PreparedGiftClaim
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class ClaimGiftMixinFactory(private val claimGiftInteractor: ClaimGiftInteractor) {

    fun create(coroutineScope: CoroutineScope): ClaimGiftMixin {
        return RealClaimGiftMixin(
            claimGiftInteractor = claimGiftInteractor,
            coroutineScope = coroutineScope
        )
    }
}

class RealClaimGiftMixin(
    private val claimGiftInteractor: ClaimGiftInteractor,
    private val coroutineScope: CoroutineScope
) : ClaimGiftMixin {

    override val claimingInProgressFlow = MutableStateFlow(false)

    private val pending = MutableStateFlow(false)

    override val pendingSubmission = pending.asStateFlow()

    private var completed = false

    override suspend fun claimGift(
        gift: ClaimableGift,
        prepared: PreparedGiftClaim,
        giftRecipient: MetaAccount
    ): Result<GiftSubmission<Unit>> {
        if (pending.value) return Result.failure(ClaimGiftException.PendingSubmission())

        if (completed || !claimingInProgressFlow.compareAndSet(expect = false, update = true)) {
            return Result.failure(ClaimGiftException.SubmissionInProgress())
        }

        return try {
            claimGiftInteractor.claimGift(
                claimableGift = gift,
                prepared = prepared,
                giftRecipient = giftRecipient,
                coroutineScope = coroutineScope
            ).onSuccess {
                when (it) {
                    is GiftSubmission.Completed -> completed = true
                    is GiftSubmission.ReviewRequired -> Unit
                }
            }
                .mapFailure(::mapFailure)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(mapFailure(failure))
        } finally {
            claimingInProgressFlow.value = false
        }
    }

    private fun mapFailure(failure: Throwable): ClaimGiftException {
        return when (failure) {
            is CancellationException -> throw failure
            is GiftAlreadyClaimed -> ClaimGiftException.GiftAlreadyClaimed()
            is GiftClaimInProgress -> ClaimGiftException.SubmissionInProgress()
            is EvmSubmissionException.Pending -> {
                pending.value = true
                ClaimGiftException.PendingSubmission()
            }

            is GiftBalanceCannotCoverFee -> ClaimGiftException.InsufficientFeeBalance()
            else -> ClaimGiftException.UnknownError(failure)
        }
    }
}
