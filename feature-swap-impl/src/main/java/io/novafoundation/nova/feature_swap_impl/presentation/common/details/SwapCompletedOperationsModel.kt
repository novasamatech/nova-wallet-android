package io.novafoundation.nova.feature_swap_impl.presentation.common.details

data class SwapCompletedOperationsModel(
    val title: String,
    val summary: String,
    val operations: List<SwapStageModel>,
    val time: String? = null,
)
