package io.novafoundation.nova.feature_gift_impl.presentation.common.claim

import io.novafoundation.nova.feature_gift_impl.domain.GiftSubmission
import io.novafoundation.nova.common.validation.validationError
import io.novafoundation.nova.feature_wallet_api.domain.model.PendingEvmSubmission
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_gift_impl.domain.ClaimGiftInteractor
import io.novafoundation.nova.feature_gift_impl.domain.PreparedGiftClaim
import io.novafoundation.nova.feature_gift_impl.domain.GiftBalanceCannotCoverFee
import io.novafoundation.nova.feature_gift_impl.domain.models.ClaimableGift
import io.novafoundation.nova.feature_gift_impl.domain.models.GiftAmountWithFee
import io.novafoundation.nova.feature_gift_impl.domain.models.withGiftClaimBuffer
import io.novafoundation.nova.feature_gift_impl.domain.models.GiftFee
import io.novafoundation.nova.feature_gift_impl.domain.models.forGiftSpend
import io.novafoundation.nova.feature_gift_impl.domain.models.forGiftSpendQuote
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.times
import org.mockito.Mockito.`when`
import java.math.BigDecimal
import java.math.BigInteger

class ClaimGiftFeeTest {

    private val asset = mock(Chain.Asset::class.java)

    private val fee = EvmFee(
        gasLimit = 21_000.toBigInteger(),
        gasPricing = GasPricing.Eip1559.fromBaseFee(106_500_000.toBigInteger(), BigInteger.ZERO),
        submissionOrigin = SubmissionOrigin.singleOrigin(ByteArray(20)),
        asset = asset
    )

    private val claimInteractor = mock(ClaimGiftInteractor::class.java)

    private val gift = mock(ClaimableGift::class.java)

    private val giftMetaAccount = mock(MetaAccount::class.java)

    private val giftRecipient = mock(MetaAccount::class.java)

    @Test
    fun `native gift sends reserve the exact quoted fixed gas price for the sweep`() {
        `when`(asset.type).thenReturn(Chain.Asset.Type.EvmNative)

        val sweep = fee.forGiftSpend(asset) as EvmFee

        assertEquals(GasPricing.Legacy(fee.gasPricing.expectedFeePerGas), sweep.gasPricing)
        assertEquals(fee.displayAmount, sweep.amount)
        assertEquals(fee.gasLimit, sweep.gasLimit)
    }

    @Test
    fun `the claim quote survives two blocks of base fee growth and stays within the funded fee`() {
        `when`(asset.type).thenReturn(Chain.Asset.Type.EvmNative)
        `when`(asset.chainId).thenReturn("ethereum")
        val quoted = fee.forGiftSpendQuote(asset) as EvmFee
        val base = fee.gasPricing.expectedFeePerGas

        val twoBlocksLater = fee.copy(gasPricing = GasPricing.Legacy(base * 126.toBigInteger() / 100.toBigInteger()))
        val muchLater = fee.copy(gasPricing = GasPricing.Legacy(base * 131.toBigInteger() / 100.toBigInteger()))
        assertTrue(quoted.covers(twoBlocksLater))
        assertFalse(quoted.covers(muchLater))
        assertTrue(quoted.amount < fee.withGiftClaimBuffer().amount)
    }

    @Test
    fun `ERC20 transfers preserve the selected fee model`() {
        `when`(asset.type).thenReturn(Chain.Asset.Type.EvmErc20("0x01"))
        assertEquals(fee, fee.forGiftSpend(asset))
        assertEquals(fee, fee.forGiftSpendQuote(asset))
    }

    @Test
    fun `total gift fee displays expected creation gas and the actual claim funding`() {
        val funding = fee.withGiftClaimBuffer()
        val giftFee = GiftFee(createGiftFee = fee, claimGiftFee = funding, fundingRecipient = "address")

        assertEquals(fee.displayAmount + funding.amount, giftFee.displayAmount)
        assertEquals(fee.amount + funding.amount, giftFee.amount)
    }

    @Test
    fun `funds the future claim with twice the expected fee`() {
        val claimFunding = fee.withGiftClaimBuffer()

        assertEquals(fee.displayAmount * 2.toBigInteger(), claimFunding.amount)
        assertTrue(claimFunding.amount > fee.amount)
    }

    @Test
    fun `blocks a gift at or below the reserve and shows zero claimable amount`() {
        val below = GiftAmountWithFee(amount = BigDecimal.ONE.negate(), fee = fee)
        val at = GiftAmountWithFee(amount = BigDecimal.ZERO, fee = fee)
        val above = GiftAmountWithFee(amount = BigDecimal.ONE, fee = fee)

        assertTrue(below.feeLeavesNoClaimableBalance)
        assertEquals(BigDecimal.ZERO, below.amount)
        assertTrue(at.feeLeavesNoClaimableBalance)
        assertFalse(above.feeLeavesNoClaimableBalance)
        assertEquals(BigDecimal.ONE, above.amount)
    }

    @Test
    fun `maps insufficient fee balance to a distinct error`() = runBlocking {
        val amountWithFee = GiftAmountWithFee(amount = BigDecimal.ZERO, fee = fee)
        val prepared = PreparedGiftClaim.Quoted(amountWithFee = amountWithFee, giftMetaAccount = giftMetaAccount)
        `when`(claimInteractor.claimGift(gift, prepared, giftRecipient, this))
            .thenReturn(Result.failure(GiftBalanceCannotCoverFee()))
        val mixin = claimMixin()

        val result = mixin.claimGift(gift, prepared, giftRecipient)

        assertTrue(result.exceptionOrNull() is ClaimGiftException.InsufficientFeeBalance)
        assertFalse(mixin.claimingInProgressFlow.value)
    }

    @Test
    fun `claim can be retried after reviewing an expired quote`() = runBlocking {
        val amount = GiftAmountWithFee(amount = BigDecimal.ONE, fee = fee)
        val prepared = PreparedGiftClaim.Quoted(amountWithFee = amount, giftMetaAccount = giftMetaAccount)
        `when`(claimInteractor.claimGift(gift, prepared, giftRecipient, this))
            .thenReturn(Result.success(GiftSubmission.ReviewRequired(validationError(GiftSubmission.Reason.FEE_CHANGED))))
            .thenReturn(Result.success(GiftSubmission.Completed(Unit)))
        val mixin = claimMixin()

        assertTrue(mixin.claimGift(gift, prepared, giftRecipient).getOrThrow() is GiftSubmission.ReviewRequired)
        assertTrue(mixin.claimGift(gift, prepared, giftRecipient).getOrThrow() is GiftSubmission.Completed)
    }

    @Test
    fun `does not misclassify unknown errors as insufficient fee balance`() = runBlocking {
        val amountWithFee = GiftAmountWithFee(amount = BigDecimal.ONE, fee = fee)
        val prepared = PreparedGiftClaim.Quoted(amountWithFee = amountWithFee, giftMetaAccount = giftMetaAccount)
        `when`(claimInteractor.claimGift(gift, prepared, giftRecipient, this))
            .thenReturn(Result.failure(IllegalStateException()))
        val mixin = claimMixin()

        val result = mixin.claimGift(gift, prepared, giftRecipient)

        assertTrue(result.exceptionOrNull() is ClaimGiftException.UnknownError)
    }

    @Test
    fun `a definitively failed claim allows another attempt`() = runBlocking {
        val amountWithFee = GiftAmountWithFee(amount = BigDecimal.ONE, fee = fee)
        val prepared = PreparedGiftClaim.Quoted(amountWithFee = amountWithFee, giftMetaAccount = giftMetaAccount)
        `when`(claimInteractor.claimGift(gift, prepared, giftRecipient, this))
            .thenReturn(Result.failure(EvmSubmissionException.Reverted("0x1234")))
            .thenReturn(Result.failure(EvmSubmissionException.Dropped("0x5678")))
            .thenReturn(Result.success(GiftSubmission.Completed(Unit)))
        val mixin = claimMixin()

        repeat(2) {
            assertTrue(mixin.claimGift(gift, prepared, giftRecipient).isFailure)
            assertFalse(mixin.pendingSubmission.value)
            assertFalse(mixin.claimingInProgressFlow.value)
        }
        assertTrue(mixin.claimGift(gift, prepared, giftRecipient).getOrThrow() is GiftSubmission.Completed)
    }

    @Test
    fun `failed pending claims preserve the original error and clear progress`() = runBlocking {
        val pending = PreparedGiftClaim.Pending(PendingEvmSubmission(hash = "0x1234", recipient = "0xabcd"))
        val failures = listOf(
            EvmSubmissionException.Dropped("0x1234"),
            EvmSubmissionException.Reverted("0x1234"),
            EvmSubmissionException.Rejected("0x1234", IllegalStateException())
        )
        val mixin = claimMixin()

        for (failure in failures) {
            `when`(claimInteractor.claimGift(gift, pending, giftRecipient, this)).thenReturn(Result.failure(failure))

            val error = mixin.claimGift(gift, pending, giftRecipient).exceptionOrNull()

            assertTrue(error is ClaimGiftException.UnknownError)
            assertEquals(failure, error?.cause)
            assertFalse(mixin.claimingInProgressFlow.value)
            assertFalse(mixin.pendingSubmission.value)
        }
    }

    @Test
    fun `checking a completed claim cannot submit it again`() = runBlocking<Unit> {
        val pending = PreparedGiftClaim.Pending(PendingEvmSubmission(hash = "0x1234", recipient = "0xabcd"))
        `when`(claimInteractor.claimGift(gift, pending, giftRecipient, this)).thenReturn(Result.success(GiftSubmission.Completed(Unit)))
        val mixin = claimMixin()

        assertTrue(mixin.claimGift(gift, pending, giftRecipient).isSuccess)
        assertTrue(mixin.claimGift(gift, pending, giftRecipient).isFailure)
        verify(claimInteractor, times(1)).claimGift(gift, pending, giftRecipient, this)
    }

    @Test
    fun `an unexpected thrown failure clears progress and permits another attempt`() = runBlocking {
        val prepared = PreparedGiftClaim.Quoted(amountWithFee = GiftAmountWithFee(amount = BigDecimal.ONE, fee = fee), giftMetaAccount = giftMetaAccount)
        `when`(claimInteractor.claimGift(gift, prepared, giftRecipient, this))
            .thenThrow(IllegalStateException("storage unavailable"))
            .thenReturn(Result.success(GiftSubmission.Completed(Unit)))
        val mixin = claimMixin()

        assertTrue(mixin.claimGift(gift, prepared, giftRecipient).exceptionOrNull() is ClaimGiftException.UnknownError)
        assertFalse(mixin.claimingInProgressFlow.value)
        assertTrue(mixin.claimGift(gift, prepared, giftRecipient).getOrThrow() is GiftSubmission.Completed)
    }

    @Test
    fun `does not resubmit a gift claim while its outcome is pending`() = runBlocking<Unit> {
        val amountWithFee = GiftAmountWithFee(amount = BigDecimal.ONE, fee = fee)
        val prepared = PreparedGiftClaim.Quoted(amountWithFee = amountWithFee, giftMetaAccount = giftMetaAccount)
        `when`(claimInteractor.claimGift(gift, prepared, giftRecipient, this))
            .thenReturn(Result.failure(EvmSubmissionException.Pending("0x1234")))
        val mixin = claimMixin()

        val first = mixin.claimGift(gift, prepared, giftRecipient)
        val second = mixin.claimGift(gift, prepared, giftRecipient)

        assertTrue(mixin.pendingSubmission.value)
        assertTrue(first.exceptionOrNull() is ClaimGiftException.PendingSubmission)
        assertTrue(second.exceptionOrNull() is ClaimGiftException.PendingSubmission)
        verify(claimInteractor, times(1)).claimGift(gift, prepared, giftRecipient, this)
    }

    private fun CoroutineScope.claimMixin(): RealClaimGiftMixin {
        return RealClaimGiftMixin(
            claimGiftInteractor = claimInteractor,
            coroutineScope = this
        )
    }
}
