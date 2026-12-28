package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapSession

class SwapContinuationReview(val payload: SwapPayload, val session: SwapSession)
