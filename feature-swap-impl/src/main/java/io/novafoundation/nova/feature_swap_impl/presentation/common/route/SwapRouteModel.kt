package io.novafoundation.nova.feature_swap_impl.presentation.common.route

import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.utils.images.Icon
import io.novafoundation.nova.feature_account_api.presenatation.chain.iconOrFallback
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain

class SwapRouteModel(
    val stops: List<Stop>
) {

    class Stop(val name: String, val icon: Icon? = null, val iconCornerRadiusDp: Int = 0)
}

internal fun Chain.toRouteStop() = SwapRouteModel.Stop(name = name, icon = iconOrFallback())

typealias SwapRouteState = ExtendedLoadingState<SwapRouteModel?>
