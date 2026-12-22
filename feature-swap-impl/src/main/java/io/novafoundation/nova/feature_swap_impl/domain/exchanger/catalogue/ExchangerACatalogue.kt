package io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue

import java.io.IOException

interface ExchangerACatalogue {

    @Throws(IOException::class)
    suspend fun availablePairs(): List<ExchangerASwapPair>
}
