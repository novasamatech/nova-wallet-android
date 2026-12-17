package io.novafoundation.nova.feature_swap_impl.presentation.fee

import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.common.mixin.api.Retriable
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapBreakdownLoader
import io.novafoundation.nova.feature_swap_impl.presentation.fee.model.SwapFeeModel

class SwapFeeViewModel internal constructor(
    breakdownLoader: SwapBreakdownLoader,
    formatter: SwapFeeDetailsFormatter,
) : BaseViewModel(), Retriable by breakdownLoader {

    val fees = breakdownLoader.observe<SwapFeeModel?>(
        scope = viewModelScope,
        formatOperation = { state, _ -> formatter.format(state.fee) },
        formatHistory = { history -> history?.let(formatter::formatHistory) },
    )
}
