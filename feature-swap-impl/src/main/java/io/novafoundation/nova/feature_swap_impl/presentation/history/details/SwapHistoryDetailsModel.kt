package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import android.graphics.drawable.Drawable
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_swap_api.presentation.view.bottomSheet.description.SwapRateDescriptionMode
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapPartModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.route.SwapRouteModel
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.model.FeeDisplay
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetsView
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain

class SwapHistoryDetailsModel(
    val date: String?,
    val status: String,
    val appearance: Appearance,
    val message: String?,
    val rate: Rate?,
    val route: SwapRouteModel,
    val fee: FeeDisplay?,
    val accounts: List<Row>,
    val parts: List<SwapPartModel>,
    val support: Support?,
    val amount: AmountModel,
    val assets: SwapAssetsView.Model?,
    val button: Button? = null,
    val warning: String? = null,
    val continuation: Continuation? = null,
) {

    enum class Appearance(@ColorRes val color: Int, @DrawableRes val icon: Int?, @ColorRes val tint: Int? = color) {
        PENDING(color = R.color.button_text_accent, icon = null),
        COMPLETED(color = R.color.text_positive, icon = R.drawable.ic_checkmark_circle_16),
        FAILED(color = R.color.text_negative, icon = R.drawable.ic_red_cross),
        WARNING(color = R.color.text_warning, icon = R.drawable.ic_warning_filled),
        REFUNDED(color = R.color.text_secondary, icon = R.drawable.ic_swap_stage_refund, tint = null),
        IDLE(color = R.color.text_secondary, icon = R.drawable.ic_time_16),
    }

    class Continuation(
        val progress: String?,
        val title: String,
        val subtitle: String,
        val firstStep: Int,
        val exchangeId: String?,
        val route: SwapRouteModel,
        val fee: FeeDisplay?,
    )

    class Rate(val value: String, val description: SwapRateDescriptionMode)

    sealed interface Button {

        val id: SwapHistoryItemId

        @get:StringRes
        val label: Int

        data class Continue(override val id: SwapHistoryItemId) : Button {

            override val label = R.string.common_continue
        }

        class Repeat(override val id: SwapHistoryItemId, val payload: SwapSettingsPayload.RepeatOperation) : Button {

            override val label = R.string.swap_repeat_operation
        }
    }

    class Support(@StringRes val label: Int, val url: String)

    class Row(
        @StringRes val title: Int,
        val value: CharSequence,
        val secondary: String? = null,
        val action: Action? = null,
        val icon: Drawable? = null,
    )

    sealed interface Action {

        class CopyExchangeId(val value: String) : Action

        class Info(@StringRes val title: Int, val value: String) : Action

        class External(val type: ExternalActions.Type, val chain: Chain) : Action
    }
}
