package io.novafoundation.nova.feature_swap_impl.presentation.route

import android.util.Log
import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.common.domain.onError
import io.novafoundation.nova.common.mixin.api.Retriable
import io.novafoundation.nova.common.data.network.AppLinksProvider
import io.novafoundation.nova.common.mixin.api.Browserable
import io.novafoundation.nova.common.utils.withSafeLoading
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationLoader
import kotlinx.coroutines.flow.map

class SwapRouteViewModel(
    private val operationLoader: SwapOperationLoader,
    private val formatter: SwapRouteDetailsFormatter,
    private val router: SwapRouter,
    private val appLinksProvider: AppLinksProvider,
    operationPayload: SwapOperationPayload,
) : BaseViewModel(), Retriable by operationLoader, Browserable.Presentation by Browserable() {

    private val swapState = operationLoader.state(viewModelScope).shareInBackground()

    val swapRoute = swapState
        .map { formatter.format(fee = it.fee, metaAccountId = operationPayload.metaAccountId) }
        .withSafeLoading()
        .onError { Log.e("Swaps", "Could not prepare the swap route", it) }
        .shareInBackground()

    val showProviderTerms = swapState.map { it.quote.hasExternalStep }.shareInBackground()

    val showRouteDescription = showProviderTerms.map { !it }

    fun termsClicked() {
        showBrowser(appLinksProvider.changeNowTermsUrl)
    }

    fun backClicked() {
        router.back()
    }
}
