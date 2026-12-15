package io.novafoundation.nova.feature_swap_impl.data.exchanger

import java.io.IOException
import io.novafoundation.nova.common.data.storage.DebugSettings
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAQuoteArgs
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAAmountConstraints
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAQuoteResult

class ExchangerAQuoteRepository(
    private val source: ExchangerASource,
    private val amountConstraints: ExchangerAAmountConstraints,
    private val debugSettings: DebugSettings,
) {

    @Throws(IOException::class)
    suspend fun quote(args: ExchangerAQuoteArgs): ExchangerAQuoteResult {
        val request = mapExchangerAQuoteRequest(args, amountConstraints)
        val simulation = debugSettings.changeNowSimulation()
        val response = source.quote(request, simulation)
        return mapExchangerAQuote(response, args, simulation)
    }
}
