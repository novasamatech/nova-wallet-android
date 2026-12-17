package io.novafoundation.nova.feature_swap_impl.presentation.common.details

data class SwapStageModel(
    val title: String,
    val status: SwapStageStatus,
    val subtitle: String? = null,
)
