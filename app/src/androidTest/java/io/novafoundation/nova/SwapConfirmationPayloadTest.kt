package io.novafoundation.nova

import android.os.Bundle
import android.os.Parcel
import androidx.test.annotation.UiThreadTest
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.novafoundation.nova.common.utils.KEY_PAYLOAD
import io.novafoundation.nova.common.utils.payload
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapDirectionParcel
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeeAmountPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeeSegmentPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapGasPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapQuotePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapRouteEdgePayload
import io.novafoundation.nova.feature_swap_impl.presentation.execution.SwapExecutionFragment
import io.novafoundation.nova.feature_swap_impl.presentation.confirmation.SwapConfirmationFragment
import io.novafoundation.nova.feature_wallet_api.presentation.model.AssetPayload
import io.novafoundation.nova.feature_wallet_api.presentation.model.fullChainAssetId
import java.math.BigInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SwapConfirmationPayloadTest {

    private val pay = AssetPayload(chainId = "hub", chainAssetId = 0)

    private val operation = SwapOperationPayload(
        metaAccountId = 42L,
        quote = SwapQuotePayload(
            assetIn = pay,
            assetOut = AssetPayload(chainId = "bittensor", chainAssetId = 0),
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
        fee = SwapFeePayload(
            segments = emptyList(),
            intermediateFees = SwapFeeAmountPayload(asset = pay, amount = BigInteger.ZERO),
            maxAdditionalDeduction = BigInteger.ZERO,
        ),
        returnToTab = true,
    )

    @Test
    @UiThreadTest
    fun restoresReviewWithTheConfirmedOperation() {
        for (type in listOf(SwapExchangeType.HYDRATION, SwapExchangeType.EXCHANGER_A)) {
            val payload = operationFor(type)
            val arguments = SwapConfirmationFragment.createPayload(payload)
            assertEquals(setOf(KEY_PAYLOAD), arguments.keySet())
            val restored = restoreReview(arguments).payload<SwapOperationPayload>()
            assertOperation(payload, restored)
        }
    }

    @Test
    @UiThreadTest
    fun restoresEvmGasAndSignerAcrossReviewAndExecution() {
        val gasLimit = 21_000.toBigInteger()
        val gasPrice = 11.toBigInteger()
        val quotes = listOf(
            SwapGasPayload.Legacy(gasLimit = gasLimit, gasPrice = gasPrice),
            SwapGasPayload.Eip1559(
                gasLimit = gasLimit,
                maxPriorityFeePerGas = BigInteger.ONE,
                maxFeePerGas = gasPrice,
                expectedFeePerGas = 6.toBigInteger(),
            )
        )
        for (gas in quotes) {
            val signer = ByteArray(20) { 7 }
            val submission = SwapFeeAmountPayload(
                asset = pay,
                amount = gasLimit * gasPrice,
                executingAccount = signer,
                signingAccount = signer,
                gas = gas,
            )
            val segment = SwapFeeSegmentPayload(
                assetIn = pay,
                assetOut = operation.quote.assetOut,
                submissionFee = submission,
                paidByAccount = emptyList(),
                paidFromAmount = emptyList(),
                serviceCommission = null,
                displayComponents = emptyList(),
                amountIn = operation.quote.amountIn,
                amountOut = operation.quote.amountOut,
                amountOutMin = operation.quote.amountOut,
            )
            val payload = operationFor(SwapExchangeType.EXCHANGER_A).copy(fee = operation.fee.copy(segments = listOf(segment)))
            val reviewed = restoreReview(SwapConfirmationFragment.createPayload(payload)).payload<SwapOperationPayload>()
            val fragment = SwapExecutionFragment().apply { arguments = roundTrip(SwapExecutionFragment.createPayload(reviewed)) }
            val restored = fragment.payload<SwapOperationPayload>().fee.segments.single().submissionFee
            assertEquals(gas, restored.gas)
            assertEquals(submission.amount, restored.amount)
            assertArrayEquals(signer, restored.executingAccount)
            assertArrayEquals(signer, restored.signingAccount)
        }
    }

    @Test
    @UiThreadTest
    fun restoresExecutionWithTheConfirmedOperation() {
        for (type in listOf(SwapExchangeType.HYDRATION, SwapExchangeType.EXCHANGER_A)) {
            val payload = operationFor(type)
            val arguments = SwapExecutionFragment.createPayload(payload)
            assertEquals(setOf(KEY_PAYLOAD), arguments.keySet())
            val fragment = SwapExecutionFragment().apply { this.arguments = roundTrip(arguments) }
            val restored = fragment.payload<SwapOperationPayload>()
            assertOperation(payload, restored)
        }
    }

    private fun operationFor(type: SwapExchangeType): SwapOperationPayload {
        val route = listOf(
            SwapRouteEdgePayload(
                assetIn = operation.quote.assetIn,
                assetOut = operation.quote.assetOut,
                exchange = if (type == SwapExchangeType.EXCHANGER_A) {
                    SwapRouteEdgePayload.Exchange.ExchangerA(payAssetId = 31, receiveAssetId = 47)
                } else {
                    SwapRouteEdgePayload.Exchange.OnChain(type)
                },
                pool = null,
                quotedAmount = operation.quote.amountIn,
                quote = operation.quote.amountOut,
            )
        )
        return operation.copy(quote = operation.quote.copy(route = route))
    }

    private fun assertOperation(expected: SwapOperationPayload, actual: SwapOperationPayload) {
        assertEquals(expected.metaAccountId, actual.metaAccountId)
        assertEquals(expected.slippage, actual.slippage, 0.0)
        assertEquals(expected.returnToTab, actual.returnToTab)
        assertEquals(expected.dustCheckFee, actual.dustCheckFee)
        assertEquals(expected.quote.assetIn.fullChainAssetId, actual.quote.assetIn.fullChainAssetId)
        assertEquals(expected.quote.assetOut.fullChainAssetId, actual.quote.assetOut.fullChainAssetId)
        assertEquals(expected.quote.amountIn, actual.quote.amountIn)
        assertEquals(expected.quote.amountOut, actual.quote.amountOut)
        assertEquals(expected.quote.requestedAmount, actual.quote.requestedAmount)
        assertEquals(expected.quote.direction, actual.quote.direction)
        assertEquals(expected.quote.route.single().exchange, actual.quote.route.single().exchange)
        assertEquals(expected.quote.route.single().exchangeType, actual.quote.route.single().exchangeType)
        assertEquals(expected.quote.route.single().assetIn.fullChainAssetId, actual.quote.route.single().assetIn.fullChainAssetId)
        assertEquals(expected.quote.route.single().assetOut.fullChainAssetId, actual.quote.route.single().assetOut.fullChainAssetId)
        assertEquals(expected.quote.route.single().quotedAmount, actual.quote.route.single().quotedAmount)
        assertEquals(expected.quote.route.single().quote, actual.quote.route.single().quote)
        assertEquals(expected.fee.intermediateFees.amount, actual.fee.intermediateFees.amount)
        assertEquals(expected.fee.intermediateFees.asset.fullChainAssetId, actual.fee.intermediateFees.asset.fullChainAssetId)
        assertEquals(expected.fee.maxAdditionalDeduction, actual.fee.maxAdditionalDeduction)
    }

    private fun restoreReview(arguments: Bundle): SwapConfirmationFragment = SwapConfirmationFragment().apply {
        this.arguments = roundTrip(arguments)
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
