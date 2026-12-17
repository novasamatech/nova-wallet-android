package io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue

interface ExchangerACatalogue {

    suspend fun availablePairs(): List<ExchangerASwapPair>
}
