package io.novafoundation.nova.feature_swap_impl.presentation.common.state

import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapStartPayload
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapContinuationInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapSession
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope

class SwapContinuationLoader @Inject constructor(
    private val continuationInteractor: SwapContinuationInteractor,
    private val operationMapper: SwapOperationPayloadMapper,
) {

    suspend fun load(id: SwapHistoryItemId, scope: CoroutineScope): Result<SwapOperationPayload> {
        return continuationInteractor.review(id, scope).map { review ->
            val session = review.session
            val start = session.start as SwapSession.Start.Continue
            val order = when (val source = start.order) {
                SwapSession.Order.New -> SwapStartPayload.Order.New
                is SwapSession.Order.Interrupted -> SwapStartPayload.Order.Interrupted(source.previousAttemptId.value)
                SwapSession.Order.Unpaid -> SwapStartPayload.Order.Unpaid
            }
            val continuation = SwapStartPayload.Continue(
                swapId = session.swapId,
                orderAttemptId = session.orderAttemptId.value,
                firstStep = start.firstStep,
                order = order
            )
            operationMapper.toPayload(review.payload.toSwapState(), id.metaAccountId, returnToTab = true)
                .copy(start = continuation)
        }
    }
}
