package io.novafoundation.nova.feature_swap_impl.presentation.confirmation

import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.common.view.ButtonState
import io.novafoundation.nova.feature_swap_impl.domain.swap.endsWithSingleExternalExchange
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_impl.data.SwapTermsPreferences

internal enum class SwapConfirmationAction {
    SHOW_TERMS, EXECUTE, UNAVAILABLE
}

internal fun SwapQuote.confirmationAction(
    agreedForReview: Boolean,
    preferences: SwapTermsPreferences,
    regionUnavailable: Boolean = false,
): SwapConfirmationAction {
    if (!hasExternalStep) return SwapConfirmationAction.EXECUTE
    if (regionUnavailable) return SwapConfirmationAction.UNAVAILABLE

    val exchangeType = SwapExchangeType.EXCHANGER_A
    if (!endsWithSingleExternalExchange()) return SwapConfirmationAction.UNAVAILABLE

    return if (agreedForReview || preferences.isAccepted(exchangeType)) {
        SwapConfirmationAction.EXECUTE
    } else {
        SwapConfirmationAction.SHOW_TERMS
    }
}

internal fun SwapConfirmationAction.buttonState(loading: Boolean, busy: Boolean, blocked: Boolean = false): ButtonState = when (this) {
    SwapConfirmationAction.UNAVAILABLE -> ButtonState.DISABLED
    SwapConfirmationAction.SHOW_TERMS, SwapConfirmationAction.EXECUTE -> when {
        loading || blocked -> ButtonState.DISABLED
        busy -> ButtonState.PROGRESS
        else -> ButtonState.NORMAL
    }
}
