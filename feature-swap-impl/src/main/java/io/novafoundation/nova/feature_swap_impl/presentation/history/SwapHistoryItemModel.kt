package io.novafoundation.nova.feature_swap_impl.presentation.history

import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId

data class SwapHistoryItemModel(
    val id: SwapHistoryItemId,
    val pair: String,
    val amount: CharSequence,
    val status: String,
    val date: String?,
    val createdAt: Long? = null,
)
