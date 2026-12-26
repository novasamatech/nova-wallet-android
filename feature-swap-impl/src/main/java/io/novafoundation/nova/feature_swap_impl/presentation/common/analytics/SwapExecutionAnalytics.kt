package io.novafoundation.nova.feature_swap_impl.presentation.common.analytics

import io.novafoundation.nova.analytics.AmountBucket
import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.analytics.DurationBucket
import io.novafoundation.nova.analytics.SlippageBucket
import io.novafoundation.nova.analytics.SwapRouteKind
import io.novafoundation.nova.analytics.SwapStage
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import io.novafoundation.nova.feature_wallet_api.data.repository.UsdRateRepository
import io.novafoundation.nova.feature_wallet_api.data.repository.planksToUsd
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import javax.inject.Inject

class SwapExecutionAnalytics @Inject constructor(
    private val analyticsService: AnalyticsService,
    private val usdRateRepository: UsdRateRepository,
    private val chainRegistry: ChainRegistry,
) {

    fun abandonedOnConfirm() {
        analyticsService.track(AnalyticsEvent.SwapAbandoned(SwapStage.CONFIRM))
    }

    suspend fun failed(error: Throwable, routeKind: SwapRouteKind) = analyticsService.trackSwapEvent {
        AnalyticsEvent.SwapFailed(reason = error.toSwapFailureReason(), routeKind = routeKind)
    }

    suspend fun confirmed(payload: SwapPayload) = analyticsService.trackSwapEvent {
        val quote = payload.swapQuote
        val usdAmount = usdRateRepository.planksToUsd(quote.assetIn, quote.planksIn)
        AnalyticsEvent.SwapConfirmed(
            amountBucket = AmountBucket.fromOrUnknown(usdAmount),
            slippageBucket = SlippageBucket.from(payload.slippage.inPercents),
            assetIn = quote.assetIn.symbol.value,
            assetOut = quote.assetOut.symbol.value,
            networkIn = chainRegistry.getChain(quote.assetIn.chainId).name,
            networkOut = chainRegistry.getChain(quote.assetOut.chainId).name,
            routeKind = quote.toAnalyticsRouteKind()
        )
    }

    suspend fun completed(quote: SwapQuote, confirmedAt: Long) = analyticsService.trackSwapEvent {
        val usdAmount = usdRateRepository.planksToUsd(quote.assetIn, quote.planksIn)
        AnalyticsEvent.SwapCompleted(
            amountBucket = AmountBucket.fromOrUnknown(usdAmount),
            durationBucket = DurationBucket.from(System.currentTimeMillis() - confirmedAt),
            assetIn = quote.assetIn.symbol.value,
            assetOut = quote.assetOut.symbol.value,
            networkIn = chainRegistry.getChain(quote.assetIn.chainId).name,
            networkOut = chainRegistry.getChain(quote.assetOut.chainId).name,
            routeKind = quote.toAnalyticsRouteKind()
        )
    }
}
