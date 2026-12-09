package io.novafoundation.nova.feature_swap_impl.presentation.confirmation

import io.novafoundation.nova.common.view.ButtonState
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapQuotePayload
import io.novafoundation.nova.feature_swap_impl.data.SwapTermsPreferences
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA.ExchangerAAssetExchange
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrderState

internal enum class SwapConfirmationAction {
    SHOW_TERMS, SUBMIT_DEPOSIT, EXECUTE, UNAVAILABLE
}

internal fun SwapQuotePayload.isDirectExternalOrder(): Boolean = route.singleOrNull()?.exchange == ExchangerAAssetExchange.EXCHANGE_ID

internal fun SwapQuote.confirmationAction(
    agreedForReview: Boolean,
    preferences: SwapTermsPreferences,
    regionUnavailable: Boolean = false,
): SwapConfirmationAction {
    if (!hasExternalStep) return SwapConfirmationAction.EXECUTE
    if (regionUnavailable) return SwapConfirmationAction.UNAVAILABLE

    val exchangeId = ExchangerAAssetExchange.EXCHANGE_ID
    // TODO(NW-2529): Enable mixed ChangeNOW routes once their on-chain steps can execute.
    if (quotedPath.path.singleOrNull()?.edge?.exchangeId != exchangeId) return SwapConfirmationAction.UNAVAILABLE

    return if (agreedForReview || preferences.isAccepted(exchangeId)) {
        SwapConfirmationAction.SUBMIT_DEPOSIT
    } else {
        SwapConfirmationAction.SHOW_TERMS
    }
}

internal fun SwapConfirmationAction.buttonState(loading: Boolean, busy: Boolean, order: ExternalSwapOrderState): ButtonState = when (this) {
    SwapConfirmationAction.UNAVAILABLE -> ButtonState.DISABLED
    SwapConfirmationAction.SHOW_TERMS, SwapConfirmationAction.SUBMIT_DEPOSIT, SwapConfirmationAction.EXECUTE -> when {
        loading -> ButtonState.DISABLED
        busy -> ButtonState.PROGRESS
        else -> when (order) {
            ExternalSwapOrderState.NotStarted, ExternalSwapOrderState.CreationPending, ExternalSwapOrderState.Created -> ButtonState.NORMAL
            ExternalSwapOrderState.DepositSigning,
            ExternalSwapOrderState.DepositSubmissionUnknown,
            ExternalSwapOrderState.DepositSubmitted,
            ExternalSwapOrderState.DepositRejected,
            ExternalSwapOrderState.DepositBlocked,
            is ExternalSwapOrderState.OutsideSwapLimits -> ButtonState.DISABLED
        }
    }
}

internal fun ExternalSwapOrderState.hasExecution(): Boolean = when (this) {
    ExternalSwapOrderState.DepositSubmissionUnknown, ExternalSwapOrderState.DepositSubmitted, ExternalSwapOrderState.DepositRejected -> true
    ExternalSwapOrderState.NotStarted, ExternalSwapOrderState.CreationPending, ExternalSwapOrderState.Created,
    ExternalSwapOrderState.DepositSigning, ExternalSwapOrderState.DepositBlocked, is ExternalSwapOrderState.OutsideSwapLimits -> false
}
