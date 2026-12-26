package io.novafoundation.nova.feature_dapp_impl.data.repository

import com.google.gson.Gson
import io.novafoundation.nova.common.data.storage.Preferences
import io.novafoundation.nova.common.di.scope.FeatureScope
import io.novafoundation.nova.common.utils.fromJson
import io.novafoundation.nova.feature_dapp_impl.web3.metamask.model.MetamaskChain
import javax.inject.Inject

interface DefaultMetamaskChainRepository {

    fun getDefaultMetamaskChain(): MetamaskChain?

    fun saveDefaultMetamaskChain(chain: MetamaskChain)
}

private const val PREFERENCES_KEY = "RealDefaultMetamaskChainRepository.DefaultMetamaskChain"

@FeatureScope
class RealDefaultMetamaskChainRepository @Inject constructor(
    private val preferences: Preferences,
    private val gson: Gson,
) : DefaultMetamaskChainRepository {

    private val legacyEthereumRpc = Regex("https://mainnet\\.infura\\.io/v3/[^/?#]+")

    override fun getDefaultMetamaskChain(): MetamaskChain? {
        val raw = preferences.getString(PREFERENCES_KEY) ?: return null
        val chain = runCatching { gson.fromJson<MetamaskChain>(raw) }.getOrNull() ?: return null
        if (!chain.isLegacyEthereumDefault()) return chain

        val updatedChain = chain.copy(rpcUrls = MetamaskChain.ETHEREUM.rpcUrls)
        saveDefaultMetamaskChain(updatedChain)
        return updatedChain
    }

    override fun saveDefaultMetamaskChain(chain: MetamaskChain) {
        val raw = gson.toJson(chain)
        preferences.putString(PREFERENCES_KEY, raw)
    }

    private fun MetamaskChain.isLegacyEthereumDefault(): Boolean {
        val default = MetamaskChain.ETHEREUM
        return chainId == default.chainId && chainName == default.chainName &&
            nativeCurrency.name == default.nativeCurrency.name && nativeCurrency.symbol == default.nativeCurrency.symbol &&
            nativeCurrency.decimals == default.nativeCurrency.decimals && blockExplorerUrls == null && iconUrls == null &&
            rpcUrls.singleOrNull()?.matches(legacyEthereumRpc) == true
    }
}
