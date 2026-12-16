package io.novafoundation.nova.feature_swap_impl.presentation.route

import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.common.data.network.AppLinksProvider
import io.novafoundation.nova.common.mixin.api.Browserable
import io.novafoundation.nova.common.mixin.api.Retriable
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapBreakdownLoader
import io.novafoundation.nova.feature_swap_impl.presentation.route.model.SwapRouteContent

class SwapRouteViewModel internal constructor(
    breakdownLoader: SwapBreakdownLoader,
    formatter: SwapRouteDetailsFormatter,
    private val router: SwapRouter,
    private val appLinksProvider: AppLinksProvider,
) : BaseViewModel(), Retriable by breakdownLoader, Browserable.Presentation by Browserable() {

    internal val swapRoute = breakdownLoader.observe(
        scope = viewModelScope,
        formatOperation = { state, metaAccountId ->
            SwapRouteContent(
                items = formatter.format(fee = state.fee, metaAccountId = metaAccountId),
                showProviderTerms = state.quote.hasExternalStep,
            )
        },
        formatHistory = formatter::formatHistory,
    )

    fun termsClicked() {
        showBrowser(appLinksProvider.changeNowTermsUrl)
    }

    fun backClicked() {
        router.back()
    }
}
