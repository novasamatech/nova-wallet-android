package io.novafoundation.nova.feature_swap_impl.presentation.common.fee

import io.novafoundation.nova.feature_currency_api.domain.model.Currency
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_account_api.data.model.FeeBase
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeeAmountPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeePayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapFeeSegmentPayload
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapGasPayload
import io.novafoundation.nova.feature_wallet_api.presentation.model.AssetPayload
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapInteractor
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapFeePrices
import io.novafoundation.nova.feature_wallet_api.domain.model.FiatAmount
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.FiatFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.FiatConfig
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.formatter.FeeFormatter
import io.novafoundation.nova.test_shared.whenever
import java.math.BigDecimal
import java.math.BigInteger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions

class SwapFeeFormatterTest {

    private val swapInteractor = mock(SwapInteractor::class.java)

    private val fee = mock(SwapFee::class.java)

    private val currency = mock(Currency::class.java)

    private var formattedAmount: BigDecimal? = null

    private var formattedCurrency: Currency? = null

    private val fiatFormatter = object : FiatFormatter {
        override fun formatFiat(fiatAmount: BigDecimal, currency: Currency, config: FiatConfig): CharSequence {
            formattedAmount = fiatAmount
            formattedCurrency = currency
            return "localized fee"
        }
    }

    private val formatter = SwapFeeFormatter(swapInteractor = swapInteractor, fiatFormatter = fiatFormatter)

    @Test
    fun `total uses the selected currency and existing calculated fees`() = runTest {
        val total = BigDecimal("0.02")
        val amount = FiatAmount(currency = currency, price = total)

        assertEquals("localized fee", formatter.formatTotalFee(amount))
        assertEquals(total, formattedAmount)
        assertSame(currency, formattedCurrency)
    }

    @Test
    fun `unknown fiat stays unknown in the form and the fee sheet`() = runTest {
        val prices = SwapFeePrices(tokens = emptyMap(), segments = listOf(null))
        whenever(swapInteractor.calculateFeePrices(fee)).thenReturn(prices)

        assertEquals("—", formatter.formatTotalFee(null))
        val context = mock(FeeFormatter.Context::class.java)
        val display = formatter.formatFee(
            fee = fee,
            configuration = FeeFormatter.Configuration(showZeroFiat = true),
            context = context,
        )
        assertEquals("—", display.title)
        assertNull(display.subtitle)
        assertNull(formattedAmount)
    }

    @Test
    fun `a known zero fee is formatted as a real amount`() = runTest {
        val amount = FiatAmount(currency = currency, price = BigDecimal.ZERO)

        assertEquals("localized fee", formatter.formatTotalFee(amount))
        assertEquals(BigDecimal.ZERO, formattedAmount)
        assertSame(currency, formattedCurrency)
    }

    @Test
    fun `confirmed payload prices all network components once and excludes commission and converted reserves`() = runTest {
        val origin = mock(Chain.Asset::class.java)
        val deposit = mock(Chain.Asset::class.java)
        val originChain = mock(Chain::class.java)
        val depositChain = mock(Chain::class.java)
        whenever(originChain.assetsById).thenReturn(mapOf(1 to origin))
        whenever(depositChain.assetsById).thenReturn(mapOf(2 to deposit))
        val originFee = amount(chainId = "origin", assetId = 1, planks = 200)
        val deliveryFee = amount(chainId = "deposit", assetId = 2, planks = 30)
        val holdingFee = amount(chainId = "deposit", assetId = 2, planks = 70)
        val depositFee = amount(chainId = "deposit", assetId = 2, planks = 50)
        val confirmed = payload(
            segment(originFee, paidByAccount = listOf(deliveryFee), paidFromAmount = listOf(holdingFee)),
            segment(depositFee),
        )
        val total = FiatAmount(currency = currency, price = BigDecimal.TEN)
        val prices = SwapFeePrices(tokens = emptyMap(), segments = listOf(total))
        whenever(swapInteractor.calculateFeePrices(any<List<List<FeeBase>>>())).thenAnswer { call ->
            val segments = call.getArgument<List<List<FeeBase>>>(0)
            assertEquals(listOf(listOf(200, 30, 70), listOf(50)), segments.map { fees -> fees.map { it.amount.toInt() } })
            assertSame(origin, segments[0][0].asset)
            assertSame(deposit, segments[0][1].asset)
            assertSame(deposit, segments[0][2].asset)
            assertSame(deposit, segments[1][0].asset)
            prices
        }

        assertEquals("localized fee", formatter.formatConfirmedFee(confirmed, mapOf("origin" to originChain, "deposit" to depositChain)))
        assertEquals(BigDecimal.TEN, formattedAmount)
    }

    @Test
    fun `confirmed EVM fee retains the expected amount separately from its cap`() = runTest {
        val chain = mock(Chain::class.java)
        val native = mock(Chain.Asset::class.java)
        whenever(chain.assetsById).thenReturn(mapOf(0 to native))
        val fee = amount(chainId = "ethereum", assetId = 0, planks = 90).copy(
            signingAccount = ByteArray(20) { 7 },
            executingAccount = ByteArray(20) { 7 },
            gas = SwapGasPayload.Eip1559(
                gasLimit = BigInteger.TEN,
                maxPriorityFeePerGas = BigInteger.ONE,
                maxFeePerGas = 9.toBigInteger(),
                expectedFeePerGas = 5.toBigInteger(),
            ),
        )
        val prices = SwapFeePrices(tokens = emptyMap(), segments = listOf(FiatAmount(currency = currency, price = BigDecimal.ONE)))
        whenever(swapInteractor.calculateFeePrices(any<List<List<FeeBase>>>())).thenAnswer { call ->
            val restored = call.getArgument<List<List<FeeBase>>>(0).single().single()
            assertEquals(50.toBigInteger(), restored.displayAmount)
            assertEquals(90.toBigInteger(), restored.amount)
            prices
        }

        assertEquals("localized fee", formatter.formatConfirmedFee(payload(segment(fee)), mapOf("ethereum" to chain)))
    }

    @Test
    fun `a removed chain asset leaves the confirmed total unknown without pricing a partial route`() = runTest {
        val chain = mock(Chain::class.java)
        val asset = mock(Chain.Asset::class.java)
        whenever(chain.assetsById).thenReturn(mapOf(1 to asset))
        val known = amount(chainId = "origin", assetId = 1, planks = 100)
        val missing = amount(chainId = "removed", assetId = 2, planks = 100)

        assertEquals("—", formatter.formatConfirmedFee(payload(segment(known), segment(missing)), mapOf("origin" to chain)))
        assertNull(formattedAmount)
        verifyNoInteractions(swapInteractor)
    }

    private fun amount(chainId: String, assetId: Int, planks: Int) = SwapFeeAmountPayload(
        asset = AssetPayload(chainId = chainId, chainAssetId = assetId),
        amount = planks.toBigInteger(),
    )

    private fun segment(
        submission: SwapFeeAmountPayload,
        paidByAccount: List<SwapFeeAmountPayload> = emptyList(),
        paidFromAmount: List<SwapFeeAmountPayload> = emptyList(),
    ) = SwapFeeSegmentPayload(
        assetIn = submission.asset,
        assetOut = submission.asset,
        submissionFee = submission,
        paidByAccount = paidByAccount,
        paidFromAmount = paidFromAmount,
        serviceCommission = submission.copy(amount = BigInteger.valueOf(999)),
        displayComponents = emptyList(),
        amountIn = BigInteger.TEN,
        amountOut = BigInteger.TEN,
        amountOutMin = BigInteger.ONE,
    )

    private fun payload(vararg segments: SwapFeeSegmentPayload) = SwapFeePayload(
        segments = segments.toList(),
        intermediateFees = segments.first().submissionFee.copy(amount = BigInteger.valueOf(500)),
        maxAdditionalDeduction = BigInteger.TEN,
    )
}
