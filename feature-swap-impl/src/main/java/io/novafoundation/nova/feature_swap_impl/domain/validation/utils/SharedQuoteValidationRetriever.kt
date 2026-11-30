package io.novafoundation.nova.feature_swap_impl.domain.validation.utils

import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuoteArgs
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapService
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationPayload
import io.novafoundation.nova.feature_wallet_api.domain.validation.context.AssetsValidationContext
import kotlinx.coroutines.CoroutineScope
import kotlin.coroutines.coroutineContext

class SharedQuoteValidationRetriever(
    private val swapService: SwapService,
    private val assetsValidationContext: AssetsValidationContext,
    private val metaAccountId: Long? = null,
) {

    private var result: Result<SwapQuote>? = null

    suspend fun retrieveQuote(value: SwapValidationPayload): Result<SwapQuote> {
        if (result == null) {
            val assetIn = assetsValidationContext.getAsset(value.amountIn.chainAsset)
            val assetOut = assetsValidationContext.getAsset(value.amountOut.chainAsset)

            val direction = value.swapQuote.direction
            // Re-quote by the amount the user actually entered — NOT quotedPath.quotedAmount.
            val amount = when (direction) {
                SwapDirection.SPECIFIED_IN -> value.amountIn.amount
                SwapDirection.SPECIFIED_OUT -> value.amountOut.amount
            }

            val quoteArgs = SwapQuoteArgs(
                tokenIn = assetIn.token,
                tokenOut = assetOut.token,
                amount = amount,
                swapDirection = direction,
                metaAccountId = metaAccountId,
                // TODO(NW-2502): Remove this routeScope argument together with the one in SwapConfirmationViewModel
                // so validation and Review re-quote the same set of routes.
                routeScope = SwapQuoteArgs.RouteScope.ON_CHAIN
            )

            result = swapService.quote(quoteArgs, CoroutineScope(coroutineContext))
        }

        return result!!
    }
}
