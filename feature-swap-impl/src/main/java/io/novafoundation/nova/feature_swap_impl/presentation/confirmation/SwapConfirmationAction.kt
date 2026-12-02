package io.novafoundation.nova.feature_swap_impl.presentation.confirmation

import io.novafoundation.nova.common.view.ButtonState
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_impl.data.SwapTermsPreferences
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA.ExchangerAAssetExchange

internal enum class SwapConfirmationAction {
    SHOW_TERMS, EXECUTE, UNAVAILABLE
}

internal fun SwapQuote.confirmationAction(agreedForReview: Boolean, preferences: SwapTermsPreferences): SwapConfirmationAction {
    if (!hasExternalStep) return SwapConfirmationAction.EXECUTE

    val exchangeId = ExchangerAAssetExchange.EXCHANGE_ID
    val requiresAgreement = quotedPath.path.any { it.edge.exchangeId == exchangeId } && !agreedForReview && !preferences.isAccepted(exchangeId)
    if (requiresAgreement) return SwapConfirmationAction.SHOW_TERMS

    // TODO(NW-2503): Allow execution for this provider once Confirm creates an order. Persist consent after saving that order.
    return SwapConfirmationAction.UNAVAILABLE
}

internal fun SwapConfirmationAction.buttonState(loading: Boolean, busy: Boolean): ButtonState = when (this) {
    SwapConfirmationAction.UNAVAILABLE -> ButtonState.DISABLED
    SwapConfirmationAction.SHOW_TERMS, SwapConfirmationAction.EXECUTE -> when {
        loading -> ButtonState.DISABLED
        busy -> ButtonState.PROGRESS
        else -> ButtonState.NORMAL
    }
}
