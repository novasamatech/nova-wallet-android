package io.novafoundation.nova.feature_swap_impl.presentation.history.details

internal class ExternalSwapDetails(
    val status: String,
    val message: String?,
    val rows: List<SwapHistoryDetailsModel.Row>,
    val support: SwapHistoryDetailsModel.Support?,
)
