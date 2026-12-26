package io.novafoundation.nova.runtime.ethereum.gas

interface GasPriceProvider {

    suspend fun getGasPricing(): GasPricing
}
