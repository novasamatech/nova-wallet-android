package io.novafoundation.nova.feature_swap_impl.presentation.execution.model

import io.novafoundation.nova.feature_swap_impl.presentation.common.route.SwapRouteModel
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Content
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Stage
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetsView
import kotlin.time.Duration

internal class ExternalSwapExecutionModel(
    val assets: SwapAssetsView.Model,
    val rate: String,
    val executedRate: String?,
    val route: SwapRouteModel,
    val fee: CharSequence,
    val recipient: String,
    val executionTime: String?,
    val exchangeId: String,
    val content: Content,
) {
    sealed interface Content {

        class Running(
            val stage: Stage,
            val progress: String,
            val message: String,
            val countdown: Duration?,
            val steps: List<SwapProgressModel.Step>,
        ) : Content

        class Result(
            val title: String,
            val date: String?,
            val message: String?,
            val action: Action,
            val transaction: String?,
        ) : Content
    }

    enum class Stage { DEPOSIT, CONFIRMATION, PAYOUT, UNKNOWN }

    sealed interface Action {

        class ViewToken(val label: String) : Action

        data object Retry : Action

        data object ContactSupport : Action
    }
}

internal val ExternalSwapExecutionModel?.canClose: Boolean
    get() = when (val content = this?.content) {
        is Content.Running -> when (content.stage) {
            Stage.DEPOSIT -> false
            Stage.CONFIRMATION, Stage.PAYOUT, Stage.UNKNOWN -> true
        }
        is Content.Result, null -> true
    }
