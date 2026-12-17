package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.runtime.ext.Ids
import io.novafoundation.nova.test_shared.whenever
import com.google.gson.Gson
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue.RealExchangerACatalogue
import io.novafoundation.nova.runtime.ext.Geneses
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class ExchangerACatalogueTest {

    private val gson = Gson()

    private val source = mock(ExchangerASource::class.java)

    private val registry = mock(ChainRegistry::class.java)

    private val repository = ExchangerAAssetsRepository(source, registry)

    private val catalogue = RealExchangerACatalogue(repository)

    private val dot = asset(Chain.Geneses.POLKADOT_ASSET_HUB, 0)

    private val usdt = asset(Chain.Geneses.POLKADOT_ASSET_HUB, 1)

    private val usdc = asset(Chain.Geneses.POLKADOT_ASSET_HUB, 2)

    private val tao = asset(Chain.Geneses.BITTENSOR, 0)

    private val eth = asset(Chain.Ids.ETHEREUM, 0, Chain.Asset.Type.EvmNative)

    private val assetHub = chain(dot.chainId, listOf(dot, usdt, usdc))

    private val bittensor = chain(tao.chainId, listOf(tao))

    private val erc20 = asset(Chain.Ids.ETHEREUM, 1, Chain.Asset.Type.EvmErc20("0x" + "11".repeat(20)))

    private val ethereum = chain(eth.chainId, listOf(eth, erc20))

    private val chains = MutableStateFlow(listOf(assetHub, bittensor, ethereum))

    @Before
    fun setup() {
        `when`(registry.currentChains).thenReturn(chains)
    }

    @Test
    fun `catalogue resolves wallet assets and preserves separate direction flags`() = runBlocking {
        respond(remote(usdt, send = false), remote(tao, receive = false), remote(eth))

        val result = repository.assets()

        assertEquals(listOf(usdt, tao, eth), result.map { it.chainAsset })
        assertSame(usdt, result.first().chainAsset)
        assertFalse(result[0].canSend)
        assertTrue(result[0].canReceive)
        assertTrue(result[1].canSend)
        assertFalse(result[1].canReceive)
    }

    @Test
    fun `TAO and DOT are available in both directions when both flags are enabled`() = runBlocking {
        respond(remote(dot), remote(tao))

        assertEquals(listOf(dot to tao, tao to dot), directions())
    }

    @Test
    fun `each send-enabled asset pairs with every other receive-enabled asset without requiring TAO`() = runBlocking {
        val newAsset = asset(dot.chainId, 42)
        chains.value = listOf(chain(dot.chainId, listOf(dot, usdt, usdc, newAsset)))
        respond(remote(dot), remote(usdt, send = false), remote(usdc, receive = false), remote(newAsset, send = false))

        assertEquals(
            listOf(dot to usdt, dot to newAsset, usdc to dot, usdc to usdt, usdc to newAsset),
            directions()
        )
    }

    @Test
    fun `a disabled direction does not disable the reverse direction`() = runBlocking {
        respond(remote(tao, receive = false), remote(dot))
        assertEquals(listOf(tao to dot), directions())

        respond(remote(tao), remote(dot, send = false))
        assertEquals(listOf(tao to dot), directions())

        respond(remote(tao, send = false), remote(dot, receive = false))
        assertEquals(listOf(dot to tao), directions())
    }

    @Test
    fun `a single asset cannot swap with itself`() = runBlocking {
        respond(remote(dot))
        assertTrue(directions().isEmpty())

        respond(remote(dot, send = false), remote(tao, send = false))
        assertTrue(directions().isEmpty())
    }

    @Test
    fun `native and ERC20 deposits and payouts honor separate provider direction flags`() = runBlocking {
        respond(remote(eth), remote(erc20), remote(dot))

        assertEquals(listOf(eth to erc20, eth to dot, erc20 to eth, erc20 to dot, dot to eth, dot to erc20), directions())

        respond(remote(eth, receive = false), remote(erc20, send = false), remote(dot))
        assertEquals(listOf(eth to erc20, eth to dot, dot to erc20), directions())
    }

    @Test
    fun `empty backend catalogue stays empty`() = runBlocking {
        respond()

        assertTrue(repository.assets().isEmpty())
        assertTrue(catalogue.availablePairs().isEmpty())
    }

    @Test
    fun `unknown chain and unknown asset are skipped without losing known assets`() = runBlocking {
        respond(
            ExchangerAAssetRemote("unknown", 0, true, true),
            ExchangerAAssetRemote(dot.chainId, 999, true, true),
            remote(dot),
            remote(tao)
        )

        assertEquals(listOf(dot, tao), repository.assets().map { it.chainAsset })
        assertEquals(listOf(dot to tao, tao to dot), directions())
    }

    @Test
    fun `disabled paying or receiving network cannot produce a pair`() = runBlocking {
        respond(remote(dot), remote(tao))
        chains.value = listOf(chain(dot.chainId, listOf(dot), enabled = false), bittensor)
        assertTrue(catalogue.availablePairs().isEmpty())

        chains.value = listOf(assetHub, chain(tao.chainId, listOf(tao), enabled = false))
        assertTrue(catalogue.availablePairs().isEmpty())
    }

    @Test
    fun `the same symbol on different chains identifies distinct assets`() = runBlocking {
        val anotherDot = asset("another-chain", 0)
        `when`(anotherDot.symbol).thenReturn(TokenSymbol("DOT"))
        `when`(dot.symbol).thenReturn(TokenSymbol("DOT"))
        chains.value = chains.value + chain(anotherDot.chainId, listOf(anotherDot))
        respond(remote(anotherDot), remote(dot))

        assertEquals(listOf(anotherDot to dot, dot to anotherDot), directions())
    }

    @Test
    fun `subsequent loads use current backend availability and chain configuration`() = runBlocking {
        respond(remote(dot), remote(tao))
        assertEquals(listOf(dot to tao, tao to dot), directions())

        respond(remote(dot, send = false), remote(tao))
        assertEquals(listOf(tao to dot), directions())

        respond(remote(dot), remote(tao))
        chains.value = listOf(bittensor)
        assertTrue(catalogue.availablePairs().isEmpty())
    }

    @Test
    fun `missing catalogue fields fail instead of silently enabling native assets`() = runBlocking {
        val valid = """{"chainId":"${dot.chainId}","assetId":0,"send":true,"receive":true}"""
        val invalidResponses = listOf(
            valid.replace("\"assetId\":0,", ""),
            valid.replace("\"send\":true,", ""),
            valid.replace(",\"receive\":true", ""),
            valid.replace("\"chainId\":\"${dot.chainId}\",", "")
        )
        for (json in invalidResponses) {
            val asset = gson.fromJson(json, ExchangerAAssetRemote::class.java)
            `when`(source.assets()).thenReturn(listOf(asset))

            assertTrue(runCatching { repository.assets() }.exceptionOrNull() is IOException)
        }
    }

    @Test
    fun `transport failures and cancellation remain failures rather than empty catalogues`() = runBlocking {
        for (expected in listOf(IOException("Unavailable"), CancellationException("Cancelled"))) {
            doAnswer { throw expected }.`when`(source).assets()

            assertSame(expected, runCatching { catalogue.availablePairs() }.exceptionOrNull())
        }
    }

    private suspend fun directions() = catalogue.availablePairs().map { it.assetIn to it.assetOut }

    private suspend fun respond(vararg assets: ExchangerAAssetRemote) {
        `when`(source.assets()).thenReturn(assets.toList())
    }

    private fun remote(asset: Chain.Asset, send: Boolean = true, receive: Boolean = true) =
        ExchangerAAssetRemote(asset.chainId, asset.id, send, receive)

    private fun asset(chainId: String, id: Int, type: Chain.Asset.Type = Chain.Asset.Type.Native): Chain.Asset {
        val asset = mock(Chain.Asset::class.java)
        `when`(asset.chainId).thenReturn(chainId)
        `when`(asset.id).thenReturn(id)
        whenever(asset.type).thenReturn(type)
        return asset
    }

    private fun chain(id: String, assets: List<Chain.Asset>, enabled: Boolean = true): Chain {
        val chain = mock(Chain::class.java)
        val assetsById = assets.associateBy { it.id }
        `when`(chain.id).thenReturn(id)
        `when`(chain.assetsById).thenReturn(assetsById)
        `when`(chain.connectionState).thenReturn(if (enabled) Chain.ConnectionState.FULL_SYNC else Chain.ConnectionState.DISABLED)
        return chain
    }
}
