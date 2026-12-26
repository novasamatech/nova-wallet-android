package io.novafoundation.nova.feature_swap_impl.domain.exchanger

import io.novafoundation.nova.common.data.storage.DebugSettings
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote

private val SIMULATED_ORDER_ID = Regex("simulated[0-9a-f]{14}")

internal fun isSimulatedOrderId(orderId: String): Boolean = SIMULATED_ORDER_ID.matches(orderId)

@Throws(IllegalStateException::class)
internal fun DebugSettings.requireCurrentMode(quote: SwapQuote) {
    check(quote.simulation == changeNowSimulation()) { "ChangeNOW simulation changed since the quote was reviewed" }
}
