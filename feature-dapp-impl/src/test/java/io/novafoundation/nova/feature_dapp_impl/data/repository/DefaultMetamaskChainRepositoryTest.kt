package io.novafoundation.nova.feature_dapp_impl.data.repository

import com.google.gson.Gson
import io.novafoundation.nova.common.data.storage.Preferences
import io.novafoundation.nova.feature_dapp_impl.web3.metamask.model.MetamaskChain
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.test_shared.whenever
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

class DefaultMetamaskChainRepositoryTest {

    private val preferences = mock(Preferences::class.java)

    private val gson = Gson()

    private val preferencesKey = "RealDefaultMetamaskChainRepository.DefaultMetamaskChain"

    private val legacyRpc = "https://mainnet.infura.io/v3/old-test-key"

    private val repository = RealDefaultMetamaskChainRepository(preferences = preferences, gson = gson)

    @Test
    fun `standard Ethereum metadata and a single Infura URL migrate regardless of project key`() {
        val chain = MetamaskChain.ETHEREUM.copy(rpcUrls = listOf("https://mainnet.infura.io/v3/custom-project"))
        whenever(preferences.getString(preferencesKey)).thenReturn(gson.toJson(chain))

        assertEquals(MetamaskChain.ETHEREUM.rpcUrls, repository.getDefaultMetamaskChain()?.rpcUrls)
    }

    @Test
    fun `Infura URLs with a different host or a nonstandard path are preserved`() {
        for (url in listOf("https://mainnet.infura.io.example/v3/key", "$legacyRpc/extra", "$legacyRpc?param=value", "$legacyRpc#fragment")) {
            assertPreserved(MetamaskChain.ETHEREUM.copy(rpcUrls = listOf(url)))
        }
    }

    @Test
    fun `legacy Ethereum default is returned and persisted without its provider key`() {
        val legacyChain = MetamaskChain.ETHEREUM.copy(rpcUrls = listOf(legacyRpc))
        whenever(preferences.getString(preferencesKey)).thenReturn(gson.toJson(legacyChain))

        val chain = repository.getDefaultMetamaskChain()

        assertEquals(MetamaskChain.ETHEREUM.rpcUrls, chain?.rpcUrls)
        val savedJson = ArgumentCaptor.forClass(String::class.java)
        verify(preferences).putString(eq(preferencesKey), savedJson.capture())
        assertFalse(savedJson.value.contains("old-test-key"))
        val savedChain = gson.fromJson(savedJson.value, MetamaskChain::class.java)
        assertEquals(MetamaskChain.ETHEREUM.rpcUrls, savedChain.rpcUrls)
        assertEquals(legacyChain.chainId, savedChain.chainId)
    }

    @Test
    fun `custom RPC for Ethereum is preserved`() {
        val chain = MetamaskChain.ETHEREUM.copy(rpcUrls = listOf("https://custom.example/rpc"))
        assertPreserved(chain)
    }

    @Test
    fun `custom Infura chain metadata is preserved`() {
        val chain = MetamaskChain.ETHEREUM.copy(chainName = "My Ethereum", rpcUrls = listOf(legacyRpc))
        assertPreserved(chain)
    }

    @Test
    fun `multiple configured endpoints are preserved`() {
        val chain = MetamaskChain.ETHEREUM.copy(rpcUrls = listOf(legacyRpc, "https://custom.example/rpc"))
        assertPreserved(chain)
    }

    @Test
    fun `another chain with an Infura URL is preserved`() {
        val chain = MetamaskChain.ETHEREUM.copy(chainId = "0x2105", rpcUrls = listOf(legacyRpc))
        assertPreserved(chain)
    }

    @Test
    fun `public default needs no migration`() {
        assertPreserved(MetamaskChain.ETHEREUM)
    }

    @Test
    fun `missing or invalid saved chain retains the optional outcome`() {
        whenever(preferences.getString(preferencesKey)).thenReturn(null, "invalid json")

        assertNull(repository.getDefaultMetamaskChain())
        assertNull(repository.getDefaultMetamaskChain())
        verify(preferences, never()).putString(any(), any())
    }

    private fun assertPreserved(chain: MetamaskChain) {
        val raw = gson.toJson(chain)
        whenever(preferences.getString(preferencesKey)).thenReturn(raw)

        val savedChain = repository.getDefaultMetamaskChain()

        assertEquals(raw, gson.toJson(savedChain))
        verify(preferences, never()).putString(any(), any())
    }
}
