package io.novafoundation.nova.feature_swap_impl.domain.validation.utils

import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuoteArgs
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapService
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_wallet_api.domain.validation.context.AssetsValidationContext
import kotlinx.coroutines.CoroutineScope
import kotlin.coroutines.coroutineContext

class SharedQuoteValidationRetriever(
    private val swapService: SwapService,
    private val assetsValidationContext: AssetsValidationContext,
    private val metaAccountId: Long,
) {

    private var result: Result<SwapQuote>? = null

    suspend fun retrieveQuote(value: SwapPayload): Result<SwapQuote> {
        if (result == null) {
            val assetIn = assetsValidationContext.getAsset(value.amountIn.chainAsset)
            val assetOut = assetsValidationContext.getAsset(value.amountOut.chainAsset)

            val quoteArgs = SwapQuoteArgs(
                tokenIn = assetIn.token,
                tokenOut = assetOut.token,
                amount = value.swapQuote.requestedAmount,
                swapDirection = value.swapQuote.direction,
                metaAccountId = metaAccountId,
                route = value.fee.route,
            )

            result = swapService.quote(quoteArgs, CoroutineScope(coroutineContext)).mapCatching { fresh ->
                check(fresh.simulation == value.swapQuote.simulation) { "The ChangeNOW simulation changed during review" }
                fresh
            }
        }

        return result!!
    }
}
