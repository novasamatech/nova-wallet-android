package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import androidx.annotation.StringRes
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetsView
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain

class SwapHistoryDetailsModel(
    val status: String,
    val message: String?,
    val rows: List<Row>,
    val support: Support?,
    val amount: AmountModel,
    val assets: SwapAssetsView.Model?,
) {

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
