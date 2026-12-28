package io.novafoundation.nova.feature_swap_impl.presentation.main

import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.feature_swap_core_api.data.primitive.errors.SwapQuoteException
import io.novafoundation.nova.feature_swap_impl.domain.swap.QuoteProviderException
import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.common.view.ExpandableViewState
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuoteArgs
import io.novafoundation.nova.feature_swap_api.domain.model.routeId
import io.novafoundation.nova.feature_swap_api.presentation.state.SwapSettings
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transform

sealed class QuotingState {

    object Default : QuotingState()

    object Loading : QuotingState()

    data class Error(val error: Throwable) : QuotingState() {

        val retryable: Boolean = when (error) {
            is SwapQuoteException, is QuoteProviderException.AmountPrecisionExceeded, is SwapRegionUnavailableException -> false
            else -> true
        }
    }

    class PayLimit(
        val limit: QuoteProviderException.DepositLimit,
        val isIntermediateDeposit: Boolean,
    ) : QuotingState()

    data class Loaded(
        val quote: SwapQuote,
        val quoteArgs: SwapQuoteArgs,
        val origin: QuoteRefreshOrigin,
        val settings: SwapSettings,
    ) : QuotingState()
}

internal fun QuotingState.loadedOrNull(): QuotingState.Loaded? = when (this) {
    is QuotingState.Loaded -> this
    is QuotingState.PayLimit, is QuotingState.Error, QuotingState.Default, QuotingState.Loading -> null
}

internal fun QuotingState.priceImpactForDisplay(): Fraction? {
    return loadedOrNull()?.quote?.takeUnless { it.hasExternalStep }?.priceImpact
}

enum class SwapFormDetails {
    HIDDEN,
    ON_CHAIN,
    EXTERNAL;

    val isVisible: Boolean
        get() = this != HIDDEN

    val showOnChainSettings: Boolean
        get() = this == ON_CHAIN

    fun expansion(selected: ExpandableViewState?): ExpandableViewState {
        return selected ?: when (this) {
            HIDDEN, ON_CHAIN -> ExpandableViewState.COLLAPSED
            EXTERNAL -> ExpandableViewState.EXPANDED
        }
    }
}

internal fun Flow<QuotingState>.formDetails(): Flow<SwapFormDetails> = transform { state ->
    when (state) {
        is QuotingState.Loaded -> emit(if (state.quote.hasExternalStep) SwapFormDetails.EXTERNAL else SwapFormDetails.ON_CHAIN)
        is QuotingState.Error, is QuotingState.PayLimit, QuotingState.Default -> emit(SwapFormDetails.HIDDEN)
        QuotingState.Loading -> Unit // Keep the current layout while amounts and fees refresh.
    }
}.distinctUntilChanged()

enum class QuoteRefreshOrigin {
    USER_INPUT,
    SUBSCRIPTION,
}

internal class SwapFeeSnapshot(val quote: QuotingState.Loaded, val fee: SwapFee) {

    fun matchesInputs(settings: SwapSettings, metaAccountId: Long?): Boolean {
        return quote.settings == settings && quote.quoteArgs.metaAccountId == metaAccountId
    }

    fun matchesQuote(other: QuotingState.Loaded): Boolean {
        return matchesInputs(other.settings, other.quoteArgs.metaAccountId) &&
            fee.route == other.quote.quotedPath.path.map { it.edge.routeId() }
    }

    fun toSwapPayload(metaAccountId: Long): SwapPayload {
        return SwapPayload(fee, quote.quote, quote.settings.slippage, metaAccountId)
    }
}

inline fun <T> QuotingState.toLoadingState(onLoaded: (SwapQuote) -> T?): ExtendedLoadingState<T?> {
    return when (this) {
        QuotingState.Default, is QuotingState.PayLimit -> ExtendedLoadingState.Loaded(null)
        is QuotingState.Error -> ExtendedLoadingState.Error(error)
        is QuotingState.Loaded -> ExtendedLoadingState.Loaded(onLoaded(quote))
        QuotingState.Loading -> ExtendedLoadingState.Loading
    }
}
