package io.novafoundation.nova.runtime.ethereum.gas

import io.novafoundation.nova.runtime.ethereum.EvmRpcException
import io.novafoundation.nova.runtime.ethereum.requireRpcResult
import io.novafoundation.nova.runtime.ethereum.sendSuspend
import kotlinx.coroutines.CancellationException
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameterName

class AutomaticGasPriceProvider(
    private val api: Web3j,
    private val legacyProvider: LegacyGasPriceProvider
) : GasPriceProvider {

    override suspend fun getGasPricing(): GasPricing {
        val dynamicPricing = try {
            getEip1559Pricing()
        } catch (error: CancellationException) {
            throw error
        } catch (_: EvmRpcException) {
            null
        } catch (_: Exception) {
            null
        }

        return dynamicPricing ?: legacyProvider.getGasPricing()
    }

    private suspend fun getEip1559Pricing(): GasPricing.Eip1559? {
        val latestBlock = api.ethGetBlockByNumber(DefaultBlockParameterName.LATEST, false).sendSuspend().requireRpcResult().block

        if (latestBlock.baseFeePerGasRaw == null) return null

        val suggestedPriorityFee = api.ethMaxPriorityFeePerGas().sendSuspend().requireRpcResult().maxPriorityFeePerGas

        return GasPricing.Eip1559.fromBaseFee(latestBlock.baseFeePerGas, suggestedPriorityFee)
    }
}
