package io.novafoundation.nova.feature_swap_core_api.data.paths.model

import io.novafoundation.nova.common.utils.graph.Path
import io.novafoundation.nova.common.utils.graph.WeightedEdge
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import java.math.BigInteger

class QuotedPath<E>(
    val direction: SwapDirection,
    val path: Path<QuotedEdge<E>>,
    val roughFeeEstimation: PathRoughFeeEstimation,
    val netAmountOut: BigInteger,
    private val requestedAmountOut: BigInteger = netAmountOut,
) : Comparable<QuotedPath<E>> {

    private val amountOutAfterFees: BigInteger = netAmountOut - roughFeeEstimation.inAssetOut
    private val amountInAfterFees: BigInteger = firstSegmentQuote + roughFeeEstimation.inAssetIn

    override fun compareTo(other: QuotedPath<E>): Int {
        return when (direction) {
            // When we want to sell a token, the bigger the quote - the better
            SwapDirection.SPECIFIED_IN -> (amountOutAfterFees - other.amountOutAfterFees).signum()
            SwapDirection.SPECIFIED_OUT -> compareBuy(other)
        }
    }

    /** An external quote can return less than requested. Such a route wins only when no other one delivers the whole amount. */
    private fun compareBuy(other: QuotedPath<E>): Int {
        val deliversRequested = netAmountOut >= requestedAmountOut
        val otherDeliversRequested = other.netAmountOut >= other.requestedAmountOut
        if (deliversRequested != otherDeliversRequested) return deliversRequested.compareTo(otherDeliversRequested)

        // Amounts out can differ, so compare the price per received token. The smaller the price - the better
        return (other.amountInAfterFees * netAmountOut).compareTo(amountInAfterFees * other.netAmountOut)
    }
}

class WeightBreakdown private constructor(
    val individualWeights: List<Int>,
    val total: Int
) {

    companion object {

        fun <N, E : WeightedEdge<N>> fromQuotedPath(path: QuotedPath<E>): WeightBreakdown {
            val weightedPath = mutableListOf<E>()
            val individualWeights = mutableListOf<Int>()
            var weight = 0

            path.path.forEach { quotedEdge ->
                val edgeWeight = quotedEdge.edge.weightForAppendingTo(weightedPath)

                weight += edgeWeight
                weightedPath += quotedEdge.edge
                individualWeights += edgeWeight
            }

            return WeightBreakdown(individualWeights, weight)
        }
    }
}

val QuotedPath<*>.quote: BigInteger
    get() = when (direction) {
        SwapDirection.SPECIFIED_IN -> lastSegmentQuote
        SwapDirection.SPECIFIED_OUT -> firstSegmentQuote
    }

val QuotedPath<*>.quotedAmount: BigInteger
    get() = when (direction) {
        SwapDirection.SPECIFIED_IN -> firstSegmentQuotedAmount
        SwapDirection.SPECIFIED_OUT -> lastSegmentQuotedAmount
    }

val QuotedPath<*>.lastSegmentQuotedAmount: BigInteger
    get() = path.last().quotedAmount

val QuotedPath<*>.lastSegmentQuote: BigInteger
    get() = path.last().quote

val QuotedPath<*>.firstSegmentQuote: BigInteger
    get() = path.first().quote

val QuotedPath<*>.firstSegmentQuotedAmount: BigInteger
    get() = path.first().quotedAmount
