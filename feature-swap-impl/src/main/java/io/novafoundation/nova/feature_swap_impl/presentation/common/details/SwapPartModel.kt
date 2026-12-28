package io.novafoundation.nova.feature_swap_impl.presentation.common.details

import io.novafoundation.nova.feature_swap_impl.presentation.common.route.SwapRouteModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapBreakdownPayload
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Row

class SwapPartModel(
    val header: SwapStageModel,
    val time: String?,
    val route: SwapRouteModel,
    val breakdown: SwapBreakdownPayload.History,
    val stages: List<SwapStageModel>,
    val rows: List<Row>,
)
