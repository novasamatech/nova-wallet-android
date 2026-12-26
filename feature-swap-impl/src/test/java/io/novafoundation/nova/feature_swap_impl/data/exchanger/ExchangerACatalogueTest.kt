package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAAmountConstraints
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAQuoteArgs
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAQuoteResult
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
    fun `WBTC matches by contract even when the remote ID belongs to another local token`() = runBlocking {
        val contract = "0x2260fac5E5542a773Aa44fBCfeDf7C193bc2C599"
        val wbtc = asset(eth.chainId, -863964170, Chain.Asset.Type.EvmErc20(contract))
        chains.value = listOf(assetHub, chain(eth.chainId, listOf(eth, erc20, wbtc)))
        val json = """{"chainId":"${eth.chainId}","assetId":1,"tokenId":"${contract.lowercase()}","send":true,"receive":true}"""
        val hubToken = ExchangerAAssetRemote(chainId = usdt.chainId, assetId = usdt.id, send = true, receive = true, tokenId = "1984")
        respond(hubToken, gson.fromJson(json, ExchangerAAssetRemote::class.java))

        val (forward, reverse) = catalogue.availablePairs()
        assertSame(usdt, forward.assetIn)
        assertSame(wbtc, forward.assetOut)
        assertEquals(1, forward.remoteAssetOutId)
        assertSame(wbtc, reverse.assetIn)
        assertEquals(1, reverse.remoteAssetInId)
    }

    @Test
    fun `Ethereum receive tokens quote with their catalogue IDs and local withdrawal fees`() = runBlocking {
        val contracts = mapOf(
            1735999848 to "0x6b175474e89094c44da98b954eedeac495271d0f", // DAI
            2142427723 to "0xae7ab96520de3a18e5e111b5eaab095312d7fe84", // stETH
            1895555336 to "0x6c5bA91642F10282b576d91922Ae6448C9d52f4E", // PHA
            1564372048 to "0x7D1AfA7B718fb893dB30A3aBc0Cfc608AaCfeBB0", // MATIC
            -863964170 to "0x2260fac5e5542a773aa44fbcfedf7c193bc2c599", // WBTC
        )
        val response = gson.fromJson(
            """{"kind":"quote","payAmount":"1","receiveAmount":"0.1","limits":{"minPayAmount":"0.1"},"networkFees":{"withdrawal":"0.0001"}}""",
            ExchangerAQuoteRemote::class.java
        )
        whenever(eth.precision).thenReturn(18.asPrecision())
        for ((id, contract) in contracts) {
            val token = asset(eth.chainId, id, Chain.Asset.Type.EvmErc20(contract))
            whenever(token.precision).thenReturn(if (id < 0) 8.asPrecision() else 18.asPrecision())
            chains.value = listOf(chain(eth.chainId, listOf(eth, token)))
            val remoteId = if (id < 0) 42 else id
            respond(remote(eth), ExchangerAAssetRemote(chainId = eth.chainId, assetId = remoteId, send = false, receive = true, tokenId = contract))
            val pair = catalogue.availablePairs().single()
            val args = ExchangerAQuoteArgs(pair = pair, amount = java.math.BigInteger.TEN.pow(18), swapDirection = SwapDirection.SPECIFIED_IN)

            assertEquals(remoteId, mapExchangerAQuoteRequest(args, ExchangerAAmountConstraints()).to.assetId)
            val quote = mapExchangerAQuote(response, args) as ExchangerAQuoteResult.Quote
            assertSame(token, quote.amountOut.chainAsset)
            assertSame(token, quote.withdrawalFee?.chainAsset)
        }
    }

    @Test
    fun `unmatched Ethereum contracts never fall back to the local numeric ID`() = runBlocking {
        val unknown = ExchangerAAssetRemote(chainId = eth.chainId, assetId = erc20.id, send = true, receive = true, tokenId = "0x" + "22".repeat(20))
        respond(remote(eth), unknown, remote(tao))

        assertEquals(listOf(eth to tao, tao to eth), directions())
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
        `when`(chain.assets).thenReturn(assets)
        `when`(chain.isEthereumBased).thenReturn(id == Chain.Ids.ETHEREUM)
        `when`(chain.assetsById).thenReturn(assetsById)
        `when`(chain.connectionState).thenReturn(if (enabled) Chain.ConnectionState.FULL_SYNC else Chain.ConnectionState.DISABLED)
        return chain
    }
}
