package io.novafoundation.nova.feature_swap_impl.presentation.execution.model

import androidx.annotation.ColorRes
import io.novafoundation.nova.common.view.ExecutionTimerView
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRepeat
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapCompletedOperationsModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapPartModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.SwapRouteModel
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.model.FeeDisplay
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetsView

internal class SwapExecutionProgressModel(
    val title: String,
    @ColorRes val titleColor: Int = R.color.text_primary,
    val subtitle: String? = null,
    @ColorRes val subtitleColor: Int = R.color.text_secondary,
    val header: Header = Header.Standard,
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
    exchangeId: String? = null,
    val parts: List<SwapPartModel> = emptyList(),
    val primaryButton: SwapExecutionButton? = null,
    val secondaryButton: SwapExecutionButton? = null,
    val canClose: Boolean = false,
    val keepScreenOn: Boolean = false,
    val summary: Summary = Summary.Review,
) {

    val resultIcon = when (header) {
        Header.Standard -> null
        is SwapExecutionOutcome -> header.icon
    }

    val supportExchangeId = exchangeId.takeIf { header == SwapExecutionOutcome.FAILED || header == SwapExecutionOutcome.ON_HOLD }

    val detailsExchangeId = exchangeId.takeIf { supportExchangeId == null }

    val showAttention = header == SwapExecutionOutcome.ON_HOLD

    val showCloseIcon = canClose && header is SwapExecutionOutcome

    val showBack = canClose && summary !is Details

    val showOperationDetails = summary == Summary.Review || summary is Details

    val showReviewedTerms = summary == Summary.Review

    val details = summary as? Details

    val assets = when (summary) {
        is Details -> summary.assets
        is Summary.Remaining -> summary.assets
        Summary.Hidden, Summary.Review -> null
    }

    sealed interface Header {
        data object Standard : Header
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
        val rate: String?,
        val route: SwapRouteModel,
        val fee: FeeDisplay,
        val recipient: SwapExecutionRecipient?,
        val executionTime: String?,
    ) : Summary
}
