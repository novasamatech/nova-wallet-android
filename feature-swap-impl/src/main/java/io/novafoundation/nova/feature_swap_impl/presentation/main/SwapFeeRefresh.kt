package io.novafoundation.nova.feature_swap_impl.presentation.main

import io.novafoundation.nova.feature_swap_api.domain.model.SwapRouteEdgeId
import io.novafoundation.nova.feature_swap_api.domain.model.routeId
import io.novafoundation.nova.feature_swap_impl.presentation.main.QuotingState.Loaded
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val BACKGROUND_FEE_REFRESH_INTERVAL = 10.seconds

@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<QuotingState>.throttleFeeRefreshes(timeSource: TimeSource = TimeSource.Monotonic): Flow<Loaded> = flow {
    var lastFeeLoadStartedAt = timeSource.markNow() - BACKGROUND_FEE_REFRESH_INTERVAL
    var lastFeeQuote: Loaded? = null

    this@throttleFeeRefreshes
        .transformLatest { quote ->
            val state = when (quote) {
                is Loaded -> quote
                QuotingState.Default, QuotingState.Loading, is QuotingState.Error, is QuotingState.PayLimit -> return@transformLatest
            }

            delay(300.milliseconds)
            // A fee for another route cannot be shown, so waiting would only keep the form disabled.
            val sameInputs = lastFeeQuote?.settings == state.settings &&
                lastFeeQuote?.quoteArgs?.metaAccountId == state.quoteArgs.metaAccountId &&
                lastFeeQuote?.route() == state.route()
            // A market update may replace a user quote during debounce; changed inputs must still bypass the interval.
            val throttle = when (state.origin) {
                QuoteRefreshOrigin.USER_INPUT -> false
                QuoteRefreshOrigin.SUBSCRIPTION -> sameInputs
            }
            if (throttle) {
                val remainingDelay = BACKGROUND_FEE_REFRESH_INTERVAL - lastFeeLoadStartedAt.elapsedNow()
                if (remainingDelay.isPositive()) delay(remainingDelay)
            }

            lastFeeLoadStartedAt = timeSource.markNow()
            lastFeeQuote = state
            emit(state)
        }
        .collect { emit(it) }
}

private fun Loaded.route(): List<SwapRouteEdgeId> = quote.quotedPath.path.map { it.edge.routeId() }
