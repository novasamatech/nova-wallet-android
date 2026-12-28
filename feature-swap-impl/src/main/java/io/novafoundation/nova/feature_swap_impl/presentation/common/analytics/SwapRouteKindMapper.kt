package io.novafoundation.nova.feature_swap_impl.presentation.common.analytics

import io.novafoundation.nova.analytics.SwapRouteKind
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapQuotePayload

internal fun SwapQuote.toAnalyticsRouteKind(): SwapRouteKind {
    return SwapRouteKind.from(stepCount = quotedPath.path.size, hasExchanger = hasExternalStep)
}

internal fun SwapQuotePayload.toAnalyticsRouteKind(): SwapRouteKind {
    return SwapRouteKind.from(stepCount = route.size, hasExchanger = route.any { it.exchangeType == SwapExchangeType.EXCHANGER_A })
}
