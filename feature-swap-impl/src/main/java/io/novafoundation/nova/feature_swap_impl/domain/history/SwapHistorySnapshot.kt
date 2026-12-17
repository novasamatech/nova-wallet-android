package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey

class SwapHistorySnapshot(val records: List<SwapHistoryRecord>, val orderKeys: Set<OrderAttemptKey>)
