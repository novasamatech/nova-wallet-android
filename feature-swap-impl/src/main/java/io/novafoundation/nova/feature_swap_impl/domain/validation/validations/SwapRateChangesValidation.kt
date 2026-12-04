package io.novafoundation.nova.feature_swap_impl.domain.validation.validations

import io.novafoundation.nova.common.validation.ValidationStatus
import io.novafoundation.nova.common.validation.validOrError
import io.novafoundation.nova.feature_swap_api.domain.model.acceptsAmounts
import io.novafoundation.nova.feature_swap_api.domain.model.swapRate
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidation
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationFailure
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationFailure.NewRateExceededSlippage
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_swap_impl.domain.swap.reviewedSwapLimit
import io.novafoundation.nova.feature_swap_impl.domain.validation.utils.SharedQuoteValidationRetriever

class SwapRateChangesValidation(
    private val quoteValidationRetriever: SharedQuoteValidationRetriever,
) : SwapValidation {

    override suspend fun validate(value: SwapPayload): ValidationStatus<SwapValidationFailure> {
        val newQuote = quoteValidationRetriever.retrieveQuote(value).getOrThrow()
        val withinSlippage = value.reviewedSwapLimit().acceptsAmounts(newQuote.planksIn, newQuote.planksOut)

        return validOrError(withinSlippage) {
            NewRateExceededSlippage(
                assetIn = value.amountIn.chainAsset,
                assetOut = value.amountOut.chainAsset,
                selectedRate = value.swapQuote.swapRate(),
                newRate = newQuote.swapRate()
            )
        }
    }
}
