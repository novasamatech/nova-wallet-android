package io.novafoundation.nova.feature_swap_impl.presentation.history

import androidx.annotation.StringRes
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep

enum class SwapHistoryRouteFilter(@StringRes val title: Int) {
    ALL(R.string.common_all),
    ON_CHAIN(R.string.swap_history_on_chain_filter),
    EXTERNAL(R.string.swap_history_external_filter),
    MIXED(R.string.swap_history_mixed_filter);

    fun matches(record: SwapHistoryRecord): Boolean = when (this) {
        ALL -> true
        ON_CHAIN -> record.steps.none { it is SwapHistoryStep.ExchangerA }
        EXTERNAL -> record.steps.any { it is SwapHistoryStep.ExchangerA }
        MIXED -> record.steps.any { it is SwapHistoryStep.ExchangerA } && record.steps.any { it is SwapHistoryStep.OnChain }
    }
}
