package io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue

import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge

internal interface ExchangerAGraphEdge : SwapGraphEdge {

    val pair: ExchangerASwapPair
}
