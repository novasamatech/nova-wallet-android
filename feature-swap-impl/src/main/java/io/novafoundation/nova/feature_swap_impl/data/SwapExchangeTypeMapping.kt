package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.core_db.model.SwapExchangeTypeLocal
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType

fun mapSwapExchangeTypeToLocal(type: SwapExchangeType): SwapExchangeTypeLocal = when (type) {
    SwapExchangeType.HYDRATION -> SwapExchangeTypeLocal.HYDRATION
    SwapExchangeType.ASSET_CONVERSION -> SwapExchangeTypeLocal.ASSET_CONVERSION
    SwapExchangeType.CROSS_CHAIN -> SwapExchangeTypeLocal.CROSS_CHAIN
    SwapExchangeType.EXCHANGER_A -> SwapExchangeTypeLocal.EXCHANGER_A
}

fun mapSwapExchangeTypeFromLocal(type: SwapExchangeTypeLocal): SwapExchangeType = when (type) {
    SwapExchangeTypeLocal.HYDRATION -> SwapExchangeType.HYDRATION
    SwapExchangeTypeLocal.ASSET_CONVERSION -> SwapExchangeType.ASSET_CONVERSION
    SwapExchangeTypeLocal.CROSS_CHAIN -> SwapExchangeType.CROSS_CHAIN
    SwapExchangeTypeLocal.EXCHANGER_A -> SwapExchangeType.EXCHANGER_A
}
