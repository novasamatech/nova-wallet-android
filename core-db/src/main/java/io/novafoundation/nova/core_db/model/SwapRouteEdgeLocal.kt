package io.novafoundation.nova.core_db.model

import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import com.google.gson.annotations.JsonAdapter
import io.novafoundation.nova.core_db.converters.SwapSimulationAdapter

data class SwapRouteEdgeLocal(
    val exchangeType: SwapExchangeTypeLocal,
    val assetIn: AssetAndChainId,
    val assetOut: AssetAndChainId,
    val poolId: String?,
    @JsonAdapter(SwapSimulationAdapter::class) val simulationScenario: ChangeNowSimulation? = null,
    val estimatedAmountInPlanks: String? = null,
    val estimatedAmountOutPlanks: String? = null,
)
