package io.novafoundation.nova.feature_swap_impl.presentation.execution

import android.util.Log
import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionProgressModel
import io.novafoundation.nova.common.utils.runCatchingCancellable
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import io.novafoundation.nova.common.utils.flowOf
import io.novafoundation.nova.feature_wallet_api.presentation.model.fullChainAssetId
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onEach
import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.SwapFeeFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapConfirmationDetailsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.createForSwap
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationLoader
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.v2.FeeLoaderMixinV2
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.asset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.SwapFeeLoaderMixin
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapState
import io.novafoundation.nova.common.utils.shareInBackground
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

internal class SwapExecutionTerms private constructor(
    val feeMixin: SwapFeeLoaderMixin,
    private val operationLoader: SwapOperationLoader,
    private val scope: CoroutineScope,
    private val progress: StateFlow<SwapExecutionProgressModel>,
    private val operationPayload: SwapOperationPayload,
    private val confirmationDetailsFormatter: SwapConfirmationDetailsFormatter,
) {

    // Signed deposits can be tracked even if the original route can no longer be reconstructed.
    private val swapStateFlow by lazy {
        with(scope) {
            operationLoader.state(scope)
                .onEach { state -> launch { feeMixin.setFee(state.fee) } }
                .shareInBackground()
        }
    }

    val detailsFlow = progress.map { it.showReviewedTerms }
        .distinctUntilChanged()
        .filter { it }
        .map {
            runCatchingCancellable { confirmationDetailsFormatter.formatReviewed(operationPayload) }
                .getOrElse { error ->
                    Log.w("Swaps", "Could not display the confirmed quote before route loading", error)
                    val state = state()
                    confirmationDetailsFormatter.format(state.quote, state.slippage)
                }
        }
        .filter { progress.value.showReviewedTerms }

    val reviewedFeeStatus
        get() = feeMixin.fee.value.takeIf { progress.value.showReviewedTerms }

    suspend fun state(): SwapState = swapStateFlow.first()

    class Factory @Inject constructor(
        private val feeLoaderMixinFactory: FeeLoaderMixinV2.Factory,
        private val swapFeeFormatter: SwapFeeFormatter,
        private val chainRegistry: ChainRegistry,
        private val confirmationDetailsFormatter: SwapConfirmationDetailsFormatter,
    ) {

        fun create(
            viewModel: BaseViewModel,
            operationLoader: SwapOperationLoader,
            operationPayload: SwapOperationPayload,
            progress: StateFlow<SwapExecutionProgressModel>,
        ): SwapExecutionTerms {
            val feeMixin = with(viewModel) {
                feeLoaderMixinFactory.createForSwap(
                    chainAssetIn = flowOf { chainRegistry.asset(operationPayload.quote.assetIn.fullChainAssetId) },
                    feeFormatter = swapFeeFormatter
                )
            }

            return SwapExecutionTerms(
                feeMixin = feeMixin,
                operationLoader = operationLoader,
                scope = viewModel.viewModelScope,
                progress = progress,
                operationPayload = operationPayload,
                confirmationDetailsFormatter = confirmationDetailsFormatter
            )
        }
    }
}
