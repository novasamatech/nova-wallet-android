package io.novafoundation.nova.feature_swap_impl.presentation.confirmation

import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.common.view.ButtonState
import io.novafoundation.nova.feature_swap_impl.domain.swap.endsWithSingleExternalExchange
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_impl.data.SwapTermsPreferences

internal enum class SwapConfirmationAction(val canConfirm: Boolean) {
    TERMS_UNCHECKED(false),
    TERMS_CHECKED(true),
    EXECUTE(true),
    UNAVAILABLE(false);

    class Terms(val checked: Boolean, val enabled: Boolean)

    fun termsModel(enabled: Boolean): Terms? = when (this) {
        TERMS_UNCHECKED -> Terms(checked = false, enabled = enabled)
        TERMS_CHECKED -> Terms(checked = true, enabled = enabled)
        EXECUTE, UNAVAILABLE -> null
    }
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

    return when {
        preferences.isAccepted(exchangeType) -> SwapConfirmationAction.EXECUTE
        agreedForReview -> SwapConfirmationAction.TERMS_CHECKED
        else -> SwapConfirmationAction.TERMS_UNCHECKED
    }
}

internal fun SwapConfirmationAction.buttonState(loading: Boolean, busy: Boolean, blocked: Boolean = false): ButtonState = when {
    !canConfirm || loading || blocked -> ButtonState.DISABLED
    busy -> ButtonState.PROGRESS
    else -> ButtonState.NORMAL
}
