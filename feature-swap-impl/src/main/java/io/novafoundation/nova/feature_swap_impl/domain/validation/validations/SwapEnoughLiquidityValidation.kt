package io.novafoundation.nova.feature_swap_impl.domain.validation.validations

import io.novafoundation.nova.common.validation.ValidationStatus
import io.novafoundation.nova.common.validation.valid
import io.novafoundation.nova.common.validation.validationError
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.feature_swap_impl.domain.swap.QuoteProviderException
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidation
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationFailure
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationPayload
import io.novafoundation.nova.feature_swap_impl.domain.validation.utils.SharedQuoteValidationRetriever

class SwapEnoughLiquidityValidation(
    private val sharedQuoteValidationRetriever: SharedQuoteValidationRetriever
) : SwapValidation {

    override suspend fun validate(value: SwapValidationPayload): ValidationStatus<SwapValidationFailure> {
        return when (sharedQuoteValidationRetriever.retrieveQuote(value).exceptionOrNull()) {
            null -> valid()
            is SwapRegionUnavailableException -> SwapValidationFailure.RegionUnavailable.validationError()
            is QuoteProviderException -> SwapValidationFailure.QuoteUnavailable.validationError()
            else -> SwapValidationFailure.NotEnoughLiquidity.validationError()
        }
    }
}
