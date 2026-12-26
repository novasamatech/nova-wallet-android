package io.novafoundation.nova.feature_swap_impl.presentation.execution.model

import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import io.novafoundation.nova.feature_swap_impl.R

internal enum class SwapExecutionOutcome(
    @StringRes val title: Int,
    @ColorRes val titleColor: Int,
    @DrawableRes val icon: Int?,
) : SwapExecutionProgressModel.Header {
    COMPLETED(R.string.common_completed, R.color.text_positive, R.drawable.ic_swap_result_success),
    FAILED(R.string.common_failed, R.color.text_negative, R.drawable.ic_swap_result_error),
    DEPOSIT_BLOCKED(R.string.swap_history_deposit_blocked, R.color.text_negative, R.drawable.ic_swap_result_error),
    EXPIRED(R.string.common_expired, R.color.text_negative, R.drawable.ic_swap_result_error),
    REFUNDED(R.string.swap_external_refunded, R.color.text_primary, R.drawable.ic_swap_result_refund),
    ON_HOLD(R.string.swap_history_on_hold, R.color.text_warning, null),
}
