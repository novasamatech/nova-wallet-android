package io.novafoundation.nova.feature_swap_impl.presentation.execution.model

import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapCompletedOperationsModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.SwapRouteModel
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRepeat
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.model.FeeDisplay
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetsView
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import kotlin.time.Duration

internal class ExternalSwapExecutionModel(
    val assets: SwapAssetsView.Model?,
    val rate: String,
    val executedRate: String?,
    val route: SwapRouteModel,
    val fee: FeeDisplay,
    val recipient: SwapExecutionRecipient?,
    val executionTime: String?,
    val exchangeId: String,
    val content: Content,
    val depositTransaction: String? = null,
    val providerDepositTransaction: String? = null,
    val repeat: SwapHistoryRepeat? = null,
    val isSimulated: Boolean = false,
    val completedOperations: SwapCompletedOperationsModel? = null,
    val trackingUnavailable: Boolean = false,
) {
    sealed interface Content {

        val stages: List<SwapStageModel>

        class Running(
            val stage: Stage,
            val progress: String,
            val message: String,
            val countdown: Duration?,
            override val stages: List<SwapStageModel>,
            val canClose: Boolean = stage != Stage.DEPOSIT,
            val action: Action? = null,
        ) : Content

        class Result(
            val outcome: SwapExecutionOutcome,
            val date: String?,
            val message: String?,
            val action: Action,
            val transaction: String?,
            val historyAction: Action.ShowHistory? = null,
            override val stages: List<SwapStageModel> = emptyList(),
        ) : Content
    }

    enum class Stage { DEPOSIT, CONFIRMATION, PAYOUT, UNKNOWN }

    sealed interface Action {

        class ViewToken(val label: String) : Action

        data class ShowHistory(val id: SwapHistoryItemId) : Action

        data object Retry : Action

        data object ContactSupport : Action

        data object Close : Action
    }
}
