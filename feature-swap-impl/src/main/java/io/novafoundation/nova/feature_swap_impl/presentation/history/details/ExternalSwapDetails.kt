package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageModel

internal class ExternalSwapDetails(
    val status: String,
    val message: String?,
    val rows: List<SwapHistoryDetailsModel.Row>,
    val support: SwapHistoryDetailsModel.Support?,
    val stages: List<SwapStageModel> = emptyList(),
    val warning: String? = null,
)
