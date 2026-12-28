package io.novafoundation.nova.feature_swap_impl.presentation.common.state

import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapStartPayload
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapSession

private const val SESSION_KEY = "swap.session"
private const val SWAP_ID = "swapId"
private const val ATTEMPT_ID = "orderAttemptId"

// Registered once per Fragment in onCreate, independently of the navigation payload and view lifecycle.
internal fun Fragment.restoreSwapSession(start: SwapStartPayload): SwapSession {
    if (start is SwapStartPayload.Continue) {
        val order = when (val source = start.order) {
            SwapStartPayload.Order.New -> SwapSession.Order.New
            is SwapStartPayload.Order.Interrupted -> SwapSession.Order.Interrupted(OrderAttemptId.fromString(source.previousAttemptId))
            SwapStartPayload.Order.Unpaid -> SwapSession.Order.Unpaid
        }
        return SwapSession(
            swapId = start.swapId,
            orderAttemptId = OrderAttemptId.fromString(start.orderAttemptId),
            start = SwapSession.Start.Continue(firstStep = start.firstStep, order = order)
        )
    }

    val saved = savedStateRegistry.consumeRestoredStateForKey(SESSION_KEY)
    val session = if (saved == null) {
        SwapSession()
    } else {
        SwapSession(
            swapId = checkNotNull(saved.getString(SWAP_ID)),
            orderAttemptId = OrderAttemptId.fromString(checkNotNull(saved.getString(ATTEMPT_ID)))
        )
    }

    savedStateRegistry.registerSavedStateProvider(SESSION_KEY) {
        bundleOf(SWAP_ID to session.swapId, ATTEMPT_ID to session.orderAttemptId.value)
    }
    return session
}
