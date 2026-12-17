package io.novafoundation.nova.feature_swap_core_api.data.primitive.model

import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.common.utils.graph.WeightedEdge
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigInteger
import kotlin.time.Duration

interface QuotableEdge : WeightedEdge<FullChainAssetId> {
    companion object {

        // Allow [0..100] precision for smaller weights
        const val DEFAULT_SEGMENT_WEIGHT = 100
    }

    suspend fun quote(
        amount: BigInteger,
        direction: SwapDirection
    ): BigInteger

    /** A floating-rate provider can return an estimate for both sides of a Receive request. */
    suspend fun quoteAmounts(amount: BigInteger, direction: SwapDirection, isIntermediate: Boolean = false): QuotedAmounts =
        QuotedAmounts(amount, quote(amount, direction))
}

data class QuotedAmounts(
    val specified: BigInteger,
    val counterpart: BigInteger,
    val executionTime: ClosedRange<Duration>? = null,
    val simulation: ChangeNowSimulation = ChangeNowSimulation.DISABLED,
    val providerWarning: String? = null,
)
