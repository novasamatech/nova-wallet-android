package io.novafoundation.nova.feature_gift_impl.presentation.common.claim

import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_gift_impl.domain.ClaimGiftInteractor
import io.novafoundation.nova.feature_gift_impl.domain.GiftBalanceCannotCoverFee
import io.novafoundation.nova.feature_gift_impl.domain.models.ClaimableGift
import io.novafoundation.nova.feature_gift_impl.domain.models.GiftAmountWithFee
import io.novafoundation.nova.feature_gift_impl.domain.models.withGiftClaimBuffer
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.times
import org.mockito.Mockito.`when`
import java.math.BigDecimal
import java.math.BigInteger

class ClaimGiftFeeTest {

    private val asset = mock(Chain.Asset::class.java)

    private val fee = EvmFee(
        21_000.toBigInteger(),
        GasPricing.Eip1559.fromBaseFee(106_500_000.toBigInteger(), BigInteger.ZERO),
        SubmissionOrigin.singleOrigin(ByteArray(20)),
        asset
    )

    private val claimInteractor = mock(ClaimGiftInteractor::class.java)

    private val analyticsService = mock(AnalyticsService::class.java)

    private val gift = mock(ClaimableGift::class.java)

    private val giftMetaAccount = mock(MetaAccount::class.java)

    private val giftRecipient = mock(MetaAccount::class.java)

    @Test
    fun `funds the future claim with twice the expected fee`() {
        val claimFunding = fee.withGiftClaimBuffer()

        assertEquals(fee.displayAmount * 2.toBigInteger(), claimFunding.amount)
        assertTrue(claimFunding.amount > fee.amount)
    }

    @Test
    fun `blocks a gift at or below the reserve and shows zero claimable amount`() {
        val below = GiftAmountWithFee(BigDecimal.ONE.negate(), fee)
        val at = GiftAmountWithFee(BigDecimal.ZERO, fee)
        val above = GiftAmountWithFee(BigDecimal.ONE, fee)

        assertTrue(below.feeLeavesNoClaimableBalance)
        assertEquals(BigDecimal.ZERO, below.amount)
        assertTrue(at.feeLeavesNoClaimableBalance)
        assertFalse(above.feeLeavesNoClaimableBalance)
        assertEquals(BigDecimal.ONE, above.amount)
    }

    @Test
    fun `maps insufficient fee balance to a distinct error and tracks it`() = runBlocking {
        val amountWithFee = GiftAmountWithFee(BigDecimal.ZERO, fee)
        `when`(claimInteractor.claimGift(gift, amountWithFee, giftMetaAccount, giftRecipient, this))
            .thenReturn(Result.failure(GiftBalanceCannotCoverFee()))
        val mixin = RealClaimGiftMixin(claimInteractor, this, analyticsService)

        val result = mixin.claimGift(gift, amountWithFee, giftMetaAccount, giftRecipient)

        assertTrue(result.exceptionOrNull() is ClaimGiftException.InsufficientFeeBalance)
        assertFalse(mixin.claimingInProgressFlow.value)
        verify(analyticsService).track(AnalyticsEvent.GiftClaimBlockedByFee)
    }

    @Test
    fun `does not track insufficient fee for other failures`() = runBlocking {
        val amountWithFee = GiftAmountWithFee(BigDecimal.ONE, fee)
        `when`(claimInteractor.claimGift(gift, amountWithFee, giftMetaAccount, giftRecipient, this))
            .thenReturn(Result.failure(IllegalStateException()))
        val mixin = RealClaimGiftMixin(claimInteractor, this, analyticsService)

        val result = mixin.claimGift(gift, amountWithFee, giftMetaAccount, giftRecipient)

        assertTrue(result.exceptionOrNull() is ClaimGiftException.UnknownError)
        verifyNoInteractions(analyticsService)
    }

    @Test
    fun `a definitively failed claim allows another attempt`() = runBlocking {
        val amountWithFee = GiftAmountWithFee(BigDecimal.ONE, fee)
        `when`(claimInteractor.claimGift(gift, amountWithFee, giftMetaAccount, giftRecipient, this))
            .thenReturn(Result.failure(EvmSubmissionException.Reverted("0x1234")))
            .thenReturn(Result.failure(EvmSubmissionException.Dropped("0x5678")))
            .thenReturn(Result.success(Unit))
        val mixin = RealClaimGiftMixin(claimInteractor, this, analyticsService)

        repeat(2) {
            assertTrue(mixin.claimGift(gift, amountWithFee, giftMetaAccount, giftRecipient).isFailure)
            assertFalse(mixin.pendingSubmission.value)
            assertFalse(mixin.claimingInProgressFlow.value)
        }
        assertTrue(mixin.claimGift(gift, amountWithFee, giftMetaAccount, giftRecipient).isSuccess)
    }

    @Test
    fun `does not resubmit a gift claim while its outcome is pending`() = runBlocking {
        val amountWithFee = GiftAmountWithFee(BigDecimal.ONE, fee)
        `when`(claimInteractor.claimGift(gift, amountWithFee, giftMetaAccount, giftRecipient, this))
            .thenReturn(Result.failure(EvmSubmissionException.Pending("0x1234")))
        val mixin = RealClaimGiftMixin(claimInteractor, this, analyticsService)

        val first = mixin.claimGift(gift, amountWithFee, giftMetaAccount, giftRecipient)
        val second = mixin.claimGift(gift, amountWithFee, giftMetaAccount, giftRecipient)

        assertTrue(mixin.pendingSubmission.value)
        assertTrue(first.exceptionOrNull() is ClaimGiftException.PendingSubmission)
        assertTrue(second.exceptionOrNull() is ClaimGiftException.PendingSubmission)
        verify(claimInteractor, times(1)).claimGift(gift, amountWithFee, giftMetaAccount, giftRecipient, this)
        verify(analyticsService).track(AnalyticsEvent.GiftClaimPending)
    }
}
