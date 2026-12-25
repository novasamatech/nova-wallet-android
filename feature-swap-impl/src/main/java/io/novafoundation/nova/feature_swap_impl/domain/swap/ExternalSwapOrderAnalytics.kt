package io.novafoundation.nova.feature_swap_impl.domain.swap

import android.util.Log
import io.novafoundation.nova.analytics.AmountBucket
import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.analytics.DurationBucket
import io.novafoundation.nova.analytics.SwapExchangerOrderStatus
import io.novafoundation.nova.analytics.SwapFailureReason
import io.novafoundation.nova.analytics.SwapRouteKind
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.feature_swap_impl.data.repository.SwapHistoryRepository
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_wallet_api.data.repository.UsdRateRepository
import io.novafoundation.nova.feature_wallet_api.data.repository.amountToUsd
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import javax.inject.Inject
import kotlinx.coroutines.flow.first

/** Describes the whole swap that the order belongs to, never the order itself. Missing analytics must not affect a deposit. */
class ExternalSwapOrderAnalytics @Inject constructor(
    private val analyticsService: AnalyticsService,
    private val historyRepository: SwapHistoryRepository,
    private val usdRateRepository: UsdRateRepository,
    private val chainRegistry: ChainRegistry,
) {

    suspend fun orderCreated(metaAccountId: Long, swapId: String) = track(metaAccountId, swapId) { swap ->
        val event = AnalyticsEvent.SwapExchangerOrderCreated(
            assetIn = swap.assetIn,
            assetOut = swap.assetOut,
            networkIn = swap.networkIn,
            networkOut = swap.networkOut,
            amountBucket = swap.amountBucket,
            routeKind = swap.routeKind,
        )
        analyticsService.track(event)
    }

    suspend fun depositSent(metaAccountId: Long, swapId: String) = track(metaAccountId, swapId) { swap ->
        val event = AnalyticsEvent.SwapExchangerDepositSent(
            assetIn = swap.assetIn,
            assetOut = swap.assetOut,
            networkIn = swap.networkIn,
            networkOut = swap.networkOut,
            amountBucket = swap.amountBucket,
            routeKind = swap.routeKind,
        )
        analyticsService.track(event)
    }

    /** Execution hands the swap over to the order after the deposit, so its result is reported here and nowhere else. */
    suspend fun orderSettled(metaAccountId: Long, order: SettledExternalOrder) = track(metaAccountId, order.swapId) { swap ->
        val duration = order.durationMillis?.let(DurationBucket::from)
        val finalEvent = AnalyticsEvent.SwapExchangerOrderFinal(
            assetIn = swap.assetIn,
            assetOut = swap.assetOut,
            networkIn = swap.networkIn,
            networkOut = swap.networkOut,
            amountBucket = swap.amountBucket,
            durationBucket = duration,
            status = order.result.toAnalyticsStatus(),
            routeKind = swap.routeKind,
        )
        analyticsService.track(finalEvent)

        when (order.result) {
            SettledExternalOrder.Result.COMPLETED -> if (duration != null) analyticsService.track(swap.completed(duration))
            SettledExternalOrder.Result.REFUNDED, SettledExternalOrder.Result.FAILED, SettledExternalOrder.Result.EXPIRED -> {
                // Without a deposit the execution never started, or has already reported why it stopped.
                if (order.depositSent) analyticsService.track(AnalyticsEvent.SwapFailed(SwapFailureReason.UNKNOWN, swap.routeKind))
            }
        }
    }

    private fun Swap.completed(duration: DurationBucket) = AnalyticsEvent.SwapCompleted(
        amountBucket = amountBucket,
        durationBucket = duration,
        assetIn = assetIn,
        assetOut = assetOut,
        networkIn = networkIn,
        networkOut = networkOut,
        routeKind = routeKind,
    )

    private fun SettledExternalOrder.Result.toAnalyticsStatus(): SwapExchangerOrderStatus = when (this) {
        SettledExternalOrder.Result.COMPLETED -> SwapExchangerOrderStatus.COMPLETED
        SettledExternalOrder.Result.REFUNDED -> SwapExchangerOrderStatus.REFUNDED
        SettledExternalOrder.Result.FAILED -> SwapExchangerOrderStatus.FAILED
        SettledExternalOrder.Result.EXPIRED -> SwapExchangerOrderStatus.EXPIRED
    }

    private suspend fun track(metaAccountId: Long, swapId: String, send: (Swap) -> Unit) {
        runCatchingCancellable {
            findSwap(metaAccountId, swapId)?.let(send)
        }.onFailure { failure ->
            Log.w("Swaps", "Could not track an external order event (${failure.javaClass.simpleName})")
        }
    }

    private suspend fun findSwap(metaAccountId: Long, swapId: String): Swap? {
        val record = historyRepository.observeDetails(metaAccountId, swapId).first() ?: return null
        val assetIn = record.steps.first().assetIn.chainAsset ?: return null
        val assetOut = record.steps.last().assetOut.chainAsset ?: return null
        return Swap(
            assetIn = assetIn.symbol.value,
            assetOut = assetOut.symbol.value,
            networkIn = chainRegistry.getChain(assetIn.chainId).name,
            networkOut = chainRegistry.getChain(assetOut.chainId).name,
            amountBucket = AmountBucket.fromOrUnknown(usdRateRepository.amountToUsd(assetIn, record.amountIn)),
            routeKind = SwapRouteKind.from(
                stepCount = record.steps.size,
                hasExchanger = record.steps.any { it is SwapHistoryStep.ExchangerA }
            ),
        )
    }

    private class Swap(
        val assetIn: String,
        val assetOut: String,
        val networkIn: String,
        val networkOut: String,
        val amountBucket: AmountBucket,
        val routeKind: SwapRouteKind,
    )
}
