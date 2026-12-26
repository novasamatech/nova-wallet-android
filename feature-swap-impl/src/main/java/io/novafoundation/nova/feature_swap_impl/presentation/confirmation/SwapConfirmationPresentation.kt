package io.novafoundation.nova.feature_swap_impl.presentation.confirmation

import androidx.annotation.StringRes
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.SwapRestrictionKind
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.swap.includesNovaFee

internal fun SwapQuote.showNovaFeeDisclaimer(): Boolean = !hasExternalStep && includesNovaFee()

@StringRes
internal fun SwapQuote.slippageDescriptionRes(): Int =
    if (hasExternalStep) R.string.swap_external_slippage_description else R.string.swap_slippage_description

internal fun SwapQuote.isRegionRestricted(): Boolean = quotedPath.path.any { it.edge.restrictionKind.value == SwapRestrictionKind.REGION }
