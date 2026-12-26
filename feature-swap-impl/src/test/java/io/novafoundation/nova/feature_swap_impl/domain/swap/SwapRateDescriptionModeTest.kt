package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.feature_swap_api.domain.model.NovaFeeChargingSwapEdge
import io.novafoundation.nova.feature_swap_api.domain.model.NovaSwapCommission
import io.novafoundation.nova.feature_swap_api.domain.model.OnChainSwapEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.presentation.view.bottomSheet.description.SwapRateDescriptionMode
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.PathRoughFeeEstimation
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedEdge
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedPath
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetWithAmount
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import java.math.BigInteger

class SwapRateDescriptionModeTest {

    private interface FeeChargingEdge : OnChainSwapEdge, NovaFeeChargingSwapEdge

    @Test
    fun `external rate is floating and only discloses Nova commission when the path charges it`() {
        val deposit = mock(SwapGraphEdge::class.java)
        val transfer = mock(OnChainSwapEdge::class.java)
        val swap = mock(FeeChargingEdge::class.java)
        val fee = NovaSwapCommission.FEE_PERCENT_DISPLAY

        assertEquals(SwapRateDescriptionMode.Floating(null), rateMode(deposit))
        assertEquals(SwapRateDescriptionMode.Floating(null), rateMode(transfer, deposit))
        assertEquals(SwapRateDescriptionMode.Floating(fee), rateMode(swap, deposit))
        assertEquals(SwapRateDescriptionMode.IncludesFee(fee), rateMode(swap))
        assertEquals(SwapRateDescriptionMode.Default, rateMode(transfer))
    }

    private fun rateMode(vararg edges: SwapGraphEdge): SwapRateDescriptionMode {
        val amount = mock(ChainAssetWithAmount::class.java)
        val path = QuotedPath(
            direction = SwapDirection.SPECIFIED_IN,
            path = edges.map { QuotedEdge(BigInteger.ONE, BigInteger.ONE, it) },
            roughFeeEstimation = PathRoughFeeEstimation.zero(),
            netAmountOut = BigInteger.ONE,
            requestedAmount = BigInteger.ONE,
        )
        return SwapQuote(amount, amount, Fraction.ZERO, path, null, path.direction, BigInteger.ONE).swapRateDescriptionMode()
    }
}
