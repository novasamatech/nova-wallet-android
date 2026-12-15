package io.novafoundation.nova.feature_swap_impl.presentation.history

import androidx.annotation.StringRes
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord

enum class SwapHistoryStatusFilter(@StringRes val title: Int) {
    ALL(R.string.common_all), ACTIVE(R.string.swap_history_active_filter), FINISHED(R.string.swap_history_finished_filter);

    fun matches(record: SwapHistoryRecord): Boolean = when (this) {
        ALL -> true
        ACTIVE -> record.isActive
        FINISHED -> when (record.status) {
            SwapHistoryRecord.Status.COMPLETED, SwapHistoryRecord.Status.REFUNDED, SwapHistoryRecord.Status.FAILED, SwapHistoryRecord.Status.EXPIRED -> true
            SwapHistoryRecord.Status.NOT_STARTED, SwapHistoryRecord.Status.PENDING, SwapHistoryRecord.Status.ON_HOLD, SwapHistoryRecord.Status.UNKNOWN -> false
        }
    }
}
