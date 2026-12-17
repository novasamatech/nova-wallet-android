package io.novafoundation.nova.feature_swap_impl.presentation.history

import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId

data class SwapHistoryItemModel(
    val id: SwapHistoryItemId,
    val title: String,
    @ColorRes val amountColor: Int,
    val indicator: Indicator?,
    val pair: String,
    val amount: CharSequence,
    val status: String,
    val date: String?,
    val createdAt: Long? = null,
) {

    enum class Indicator(@DrawableRes val icon: Int, @ColorRes val tint: Int) {
        PENDING(icon = R.drawable.ic_time_16, tint = R.color.icon_secondary),
        FAILED(icon = R.drawable.ic_red_cross, tint = R.color.icon_negative),
    }
}
