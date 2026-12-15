package io.novafoundation.nova.feature_swap_impl.presentation.execution.model

import io.novafoundation.nova.feature_swap_impl.presentation.common.route.SwapRouteModel
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRepeat
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Content
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Stage
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetsView
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import kotlin.time.Duration

internal class ExternalSwapExecutionModel(
    val assets: SwapAssetsView.Model?,
    val rate: String,
    val executedRate: String?,
    val route: SwapRouteModel,
    val fee: CharSequence,
    val recipient: String,
    val executionTime: String?,
    val exchangeId: String,
    val content: Content,
    val depositTransaction: String? = null,
    val providerDepositTransaction: String? = null,
    val repeat: SwapHistoryRepeat? = null,
    val isSimulated: Boolean = false,
    val completedSteps: List<SwapProgressModel.Step> = emptyList(),
    val trackingUnavailable: Boolean = false,
) {
    sealed interface Content {

        class Running(
            val stage: Stage,
            val progress: String,
            val message: String,
            val countdown: Duration?,
            val steps: List<SwapProgressModel.Step>,
            val canClose: Boolean = stage != Stage.DEPOSIT,
            val action: Action? = null,
        ) : Content

        class Result(
            val title: String,
            val date: String?,
            val message: String?,
            val action: Action,
            val transaction: String?,
        ) : Content
    }

    enum class Stage { DEPOSIT, CONFIRMATION, PAYOUT, UNKNOWN, ON_HOLD }

    sealed interface Action {

        class ViewToken(val label: String) : Action

        data class ShowHistory(val id: SwapHistoryItemId) : Action

        data object Retry : Action

        data object ContactSupport : Action

        data object Close : Action
    }
}

internal val ExternalSwapExecutionModel?.canClose: Boolean
    get() = when (val content = this?.content) {
        is Content.Running -> content.canClose
        is Content.Result, null -> true
    }
