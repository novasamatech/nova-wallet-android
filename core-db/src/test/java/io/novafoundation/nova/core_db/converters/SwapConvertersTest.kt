package io.novafoundation.nova.core_db.converters

import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import com.google.gson.Gson
import com.google.gson.JsonParser
import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.core_db.model.SwapExchangeTypeLocal
import io.novafoundation.nova.core_db.model.SwapFeeLocal
import io.novafoundation.nova.core_db.model.SwapRouteEdgeLocal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class SwapConvertersTest {

    private val gson = Gson()

    private val converters = SwapConverters(gson)

    private val jsonParser = JsonParser()

    @Test
    fun `route JSON preserves ordered edges and pools without asset metadata`() {
        val json = """[
            {"exchangeType":"HYDRATION","assetIn":{"chainId":"hydra","assetId":0},
             "assetOut":{"chainId":"hydra","assetId":1},"poolId":"omnipool"},
            {"exchangeType":"CROSS_CHAIN","assetIn":{"chainId":"hydra","assetId":1},
             "assetOut":{"chainId":"hub","assetId":0}}
        ]"""
        val route = converters.toRoute(json)

        assertEquals(listOf(SwapExchangeTypeLocal.HYDRATION, SwapExchangeTypeLocal.CROSS_CHAIN), route.map { it.exchangeType })
        assertEquals(AssetAndChainId(chainId = "hub", assetId = 0), route.last().assetOut)
        assertEquals("omnipool", route.first().poolId)
        assertTrue(route.all { it.estimatedAmountInPlanks == null && it.estimatedAmountOutPlanks == null })
        assertEquals(jsonParser.parse(json), jsonParser.parse(converters.fromRoute(route)))
        assertEquals(emptyList<SwapRouteEdgeLocal>(), converters.toRoute("[]"))
    }

    @Test
    fun `segment estimates survive JSON once at the batch boundaries`() {
        val amountIn = "123456789012345678901234567890"
        val amountOut = "987654321098765432109876543210"
        val json = """[
            {"exchangeType":"HYDRATION","assetIn":{"chainId":"hydra","assetId":0},
             "assetOut":{"chainId":"hydra","assetId":1},"estimatedAmountInPlanks":"$amountIn"},
            {"exchangeType":"CROSS_CHAIN","assetIn":{"chainId":"hydra","assetId":1},
             "assetOut":{"chainId":"hub","assetId":0},"estimatedAmountOutPlanks":"$amountOut"}
        ]"""
        val route = converters.toRoute(json)

        assertEquals(amountIn, route.first().estimatedAmountInPlanks)
        assertNull(route.first().estimatedAmountOutPlanks)
        assertNull(route.last().estimatedAmountInPlanks)
        assertEquals(amountOut, route.last().estimatedAmountOutPlanks)
        assertEquals(jsonParser.parse(json), jsonParser.parse(converters.fromRoute(route)))
    }

    @Test
    fun `simulation survives route storage without changing ordinary routes`() {
        val json = """[{"exchangeType":"EXCHANGER_A","assetIn":{"chainId":"in","assetId":1},
            "assetOut":{"chainId":"out","assetId":2},"simulationScenario":"EXPIRED"}]"""
        val route = converters.toRoute(json)

        assertEquals(ChangeNowSimulation.EXPIRED, route.single().simulationScenario)
        assertEquals(jsonParser.parse(json), jsonParser.parse(converters.fromRoute(route)))
    }

    @Test
    fun `fees preserve large plank values kind and signing identity`() {
        val json = """[{"segmentIndex":2,"asset":{"chainId":"hub","assetId":0},
            "amountInPlanks":"123456789012345678901234567890","kind":"SUBMISSION",
            "executingAccount":"executor","signingAccount":"signer"}]"""
        val fees = converters.toFees(json)

        assertEquals("123456789012345678901234567890", fees.single().amountInPlanks)
        assertEquals(SwapFeeLocal.Kind.SUBMISSION, fees.single().kind)
        assertEquals("signer", fees.single().signingAccount)
        assertNull(fees.single().payment)
        assertEquals(jsonParser.parse(json), jsonParser.parse(converters.fromFees(fees)))
        assertEquals(emptyList<SwapFeeLocal>(), converters.toFees("[]"))
    }

    @Test
    fun `the actual payment survives reopening without replacing the confirmed amount`() {
        val payment = SwapFeeLocal.Payment(transactionHash = "signed", amountInPlanks = "0")
        val fee = SwapFeeLocal(
            segmentIndex = 0,
            asset = AssetAndChainId(chainId = "chain", assetId = 1),
            amountInPlanks = "123456789012345678901234567890",
            kind = SwapFeeLocal.Kind.SUBMISSION,
            executingAccount = "wallet",
            signingAccount = "signer",
            payment = payment,
        )

        val restored = converters.toFees(converters.fromFees(listOf(fee))).single()

        assertEquals(fee, restored)
    }

    @Test
    fun `malformed JSON is not silently converted to an empty route or fees`() {
        assertTrue(runCatching { converters.toRoute("{") }.isFailure)
        assertTrue(runCatching { converters.toFees("{") }.isFailure)
    }
}
