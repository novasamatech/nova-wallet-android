package io.novafoundation.nova.feature_swap_impl.presentation.execution.model

import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapCompletedOperationsModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageModel
import androidx.annotation.ColorRes
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.common.view.ExecutionTimerView
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.SwapRouteModel
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRepeat
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetsView

internal class SwapExecutionProgressModel(
    val title: String,
    @ColorRes val titleColor: Int = R.color.text_primary,
    val subtitle: String? = null,
    @ColorRes val subtitleColor: Int = R.color.text_secondary,
    val timer: ExecutionTimerView.State? = null,
    val progress: String? = null,
    @ColorRes val progressColor: Int = R.color.text_secondary,
    val shimmer: Boolean = false,
    val errorBackground: Boolean = false,
    val steps: List<SwapProgressModel.Step> = emptyList(),
    val completedOperations: SwapCompletedOperationsModel? = null,
    val stages: List<SwapStageModel> = emptyList(),
    val warning: String? = null,
    val message: String? = null,
    val transaction: String? = null,
    val providerTransaction: String? = null,
    val supportId: String? = null,
    val primaryButton: SwapExecutionButton? = null,
    val secondaryButton: SwapExecutionButton? = null,
    val canClose: Boolean = false,
    val keepScreenOn: Boolean = false,
    val summary: Summary = Summary.Review,
) {

    val showOperationDetails = summary == Summary.Review || summary is Details

    val showReviewedTerms = summary == Summary.Review

    val details = summary as? Details

    val assets = when (summary) {
        is Details -> summary.assets
        is Summary.Remaining -> summary.assets
        Summary.Hidden, Summary.Review -> null
    }

    sealed interface Summary {
        class Remaining(val assets: SwapAssetsView.Model?) : Summary

        data object Hidden : Summary
        data object Review : Summary
    }

    sealed interface Action {
        data object Close : Action
        data class ShowHistory(val id: SwapHistoryItemId) : Action
        data object Retry : Action

        data class RetryOrder(val params: SwapHistoryRepeat) : Action
        data object Confirm : Action
        data class ReviewRemaining(val id: SwapHistoryItemId) : Action
        data object ViewToken : Action
        data class ContactSupport(val url: String) : Action
    }

    class Details(
        val assets: SwapAssetsView.Model?,
        val rate: String,
        val estimatedRate: String?,
        val route: SwapRouteModel,
        val fee: CharSequence,
        val recipient: String?,
        val executionTime: String?,
        val exchangeId: String?,
    ) : Summary
}
