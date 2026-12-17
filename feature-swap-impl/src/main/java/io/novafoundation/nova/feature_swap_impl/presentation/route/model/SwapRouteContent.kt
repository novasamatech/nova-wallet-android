package io.novafoundation.nova.feature_swap_impl.presentation.route.model

import androidx.annotation.StringRes
import io.novafoundation.nova.feature_swap_impl.R

internal class SwapRouteContent(
    val items: List<SwapRouteItemModel>,
    val showProviderTerms: Boolean,
) {

    @get:StringRes
    val description: Int?
        get() = when {
            items.isEmpty() -> R.string.swap_history_order_missing
            showProviderTerms -> null
            else -> R.string.swap_route_description
        }
}
