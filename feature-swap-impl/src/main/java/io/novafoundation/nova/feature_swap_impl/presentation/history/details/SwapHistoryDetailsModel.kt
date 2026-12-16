package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapCompletedOperationsModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStageModel
import androidx.annotation.StringRes
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountModel
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetsView
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain

class SwapHistoryDetailsModel(
    val status: String,
    val message: String?,
    val rows: List<Row>,
    val support: Support?,
    val amount: AmountModel,
    val assets: SwapAssetsView.Model?,
    val button: Button? = null,
    val completedOperations: SwapCompletedOperationsModel? = null,
    val stages: List<SwapStageModel> = emptyList(),
    val warning: String? = null,
) {

    sealed interface Button {

        val id: SwapHistoryItemId

        @get:StringRes
        val label: Int

        data class Continue(override val id: SwapHistoryItemId) : Button {

            override val label = R.string.common_continue
        }

        class Repeat(override val id: SwapHistoryItemId, val payload: SwapSettingsPayload.RepeatOperation) : Button {

            override val label = R.string.swap_history_repeat
        }
    }

    class Support(@StringRes val label: Int, val url: String)

    class Row(
        @StringRes val title: Int,
        val value: CharSequence,
        val secondary: String? = null,
        val action: Action? = null,
    )

    sealed interface Action {

        class Copy(val value: String) : Action

        class External(val type: ExternalActions.Type, val chain: Chain) : Action
    }
}
