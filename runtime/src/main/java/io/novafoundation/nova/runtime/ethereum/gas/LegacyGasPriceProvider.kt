package io.novafoundation.nova.runtime.ethereum.gas

import io.novafoundation.nova.runtime.ethereum.requireRpcResult
import io.novafoundation.nova.runtime.ethereum.sendSuspend
import org.web3j.protocol.Web3j

class LegacyGasPriceProvider(private val api: Web3j) : GasPriceProvider {

    override suspend fun getGasPricing(): GasPricing.Legacy {
        return GasPricing.Legacy(api.ethGasPrice().sendSuspend().requireRpcResult().gasPrice)
    }
}
