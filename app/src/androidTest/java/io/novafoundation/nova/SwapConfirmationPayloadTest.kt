package io.novafoundation.nova

import android.content.Context
import android.os.Bundle
import android.os.Parcel
import androidx.test.annotation.UiThreadTest
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.novafoundation.nova.common.utils.KEY_PAYLOAD
import io.novafoundation.nova.common.utils.payload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapDirectionParcel
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeeAmountPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapQuotePayload
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.presentation.execution.SwapExecutionPayload
import io.novafoundation.nova.feature_swap_impl.presentation.execution.SwapExecutionFragment
import io.novafoundation.nova.feature_swap_impl.presentation.confirmation.SwapConfirmationFragment
import io.novafoundation.nova.feature_swap_impl.presentation.confirmation.SwapConfirmationPayload
import io.novafoundation.nova.feature_wallet_api.presentation.model.AssetPayload
import java.math.BigInteger
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SwapConfirmationPayloadTest {

    private val pay = AssetPayload("hub", 0)

    private val operation = SwapOperationPayload(
        metaAccountId = 42L,
        quote = SwapQuotePayload(
            assetIn = pay,
            assetOut = AssetPayload("bittensor", 0),
            amountIn = BigInteger.TEN,
            amountOut = BigInteger.ONE,
            requestedAmount = BigInteger.TEN,
            priceImpact = 0.0,
            direction = SwapDirectionParcel.SPECIFIED_IN,
            route = emptyList(),
            roughFeeIn = BigInteger.ZERO,
            roughFeeOut = BigInteger.ZERO,
            executionMillis = null,
            executionBufferMillis = 0L,
        ),
        slippage = 0.01,
        fee = SwapFeePayload(emptyList(), SwapFeeAmountPayload(pay, BigInteger.ZERO), BigInteger.ZERO),
        returnToTab = true,
    )

    @Test
    @UiThreadTest
    fun restoresReviewWithItsOriginalAttempt() {
        val attemptId = OrderAttemptId.create()
        val arguments = SwapConfirmationFragment.createPayload(SwapConfirmationPayload(operation, attemptId.value))
        val restored = restoreReview(arguments).payload<SwapConfirmationPayload>()
        assertEquals(attemptId, OrderAttemptId.fromString(restored.orderAttemptId))
        assertEquals(operation.metaAccountId, restored.operation.metaAccountId)
        assertEquals(operation.quote.amountIn, restored.operation.quote.amountIn)
    }

    @Test
    @UiThreadTest
    fun restoresLegacyArgumentsAndAssignsAnIdOnlyIfMissing() {
        for (existingId in listOf(UUID.randomUUID().toString(), null)) {
            val arguments = Bundle().apply {
                putParcelable("swap_operation", operation)
                if (existingId != null) putString("swap_order_attempt", existingId)
            }
            val review = restoreReview(arguments)
            val restoredId = review.payload<SwapConfirmationPayload>().orderAttemptId
            assertEquals(restoredId, UUID.fromString(restoredId).toString())
            if (existingId != null) assertEquals(existingId, restoredId)
            assertEquals(setOf(KEY_PAYLOAD), review.requireArguments().keySet())
            val reopened = restoreReview(review.requireArguments()).payload<SwapConfirmationPayload>()
            assertEquals(restoredId, reopened.orderAttemptId)
            assertEquals(operation.metaAccountId, reopened.operation.metaAccountId)
        }
    }

    @Test
    @UiThreadTest
    fun restoresExecutionModeAndSignedAttemptWithoutCreatingAnotherId() {
        val attempt = OrderAttemptId.create()
        val external = SwapExecutionPayload.External(operation, attempt.value)
        val onChain = SwapExecutionPayload.OnChain(operation)
        for (payload in listOf(external, onChain)) {
            val arguments = SwapExecutionFragment.createPayload(payload)
            assertEquals(setOf(KEY_PAYLOAD), arguments.keySet())
            val fragment = SwapExecutionFragment().apply { this.arguments = roundTrip(arguments) }
            val restored = fragment.payload<SwapExecutionPayload>()
            assertEquals(payload::class, restored::class)
            assertEquals(operation.metaAccountId, restored.operation.metaAccountId)
            assertEquals(operation.quote.assetOut.chainId, restored.operation.quote.assetOut.chainId)
            assertEquals(operation.quote.requestedAmount, restored.operation.quote.requestedAmount)
            if (restored is SwapExecutionPayload.External) assertEquals(attempt.value, restored.orderAttemptId)
        }
    }

    private fun restoreReview(arguments: Bundle): SwapConfirmationFragment = SwapConfirmationFragment().apply {
        this.arguments = roundTrip(arguments)
        onAttach(ApplicationProvider.getApplicationContext<Context>())
    }

    private fun roundTrip(arguments: Bundle): Bundle {
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(arguments)
            parcel.setDataPosition(0)
            return requireNotNull(parcel.readBundle(javaClass.classLoader))
        } finally {
            parcel.recycle()
        }
    }
}
