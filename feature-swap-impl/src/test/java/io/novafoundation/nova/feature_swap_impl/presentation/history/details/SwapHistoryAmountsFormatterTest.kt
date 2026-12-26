package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.utils.images.Icon
import io.novafoundation.nova.feature_currency_api.domain.model.Currency
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.data.SwapHistoryPriceSource
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationFeeDisplayData
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryPay
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.createHistoryAsset
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapRecordAssetsFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFormatter
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetIdWithAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalCoinRate
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalToken
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.FiatFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.FiatConfig
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountSign
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetView
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetsView
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.whenever
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import java.math.BigDecimal
import java.math.BigInteger

class SwapHistoryAmountsFormatterTest {

    private val resourceManager = mock(ResourceManager::class.java) { call ->
        when (call.method.name) {
            "getString" -> when (call.arguments[0]) {
                R.string.swap_history_estimated_amount -> "≈ ${call.arguments[1]}"
                R.string.swap_history_unknown_token -> "Unknown token"
                else -> call.arguments[0].toString()
            }
            else -> null
        }
    }

    private val tokenFormatter = object : TokenFormatter {
        override fun formatToken(amount: BigDecimal, token: TokenSymbol, config: TokenConfig): CharSequence {
            return "${config.tokenAmountSign.signSymbol}$amount ${token.value}"
        }
    }

    private val fiatFormatter = object : FiatFormatter {
        override fun formatFiat(fiatAmount: BigDecimal, currency: Currency, config: FiatConfig): CharSequence {
            return "${if (config.estimatedFiat) "~" else ""}${currency.code} $fiatAmount"
        }
    }

    private val historyFormatter = SwapHistoryFormatter(
        tokenFormatter = tokenFormatter,
        fiatFormatter = fiatFormatter,
        resourceManager = resourceManager,
    )

    private val assetsFormatter = mock(SwapRecordAssetsFormatter::class.java)

    private val formatter = SwapHistoryAmountsFormatter(
        resourceManager = resourceManager,
        tokenFormatter = tokenFormatter,
        fiatFormatter = fiatFormatter,
        historyFormatter = historyFormatter,
        assetsFormatter = assetsFormatter,
    )

    private val input = createHistoryAsset(id = FullChainAssetId(chainId = "pay", assetId = 0), symbol = "DOT", precision = 10)

    private val output = createHistoryAsset(id = FullChainAssetId(chainId = "receive", assetId = 1), symbol = "ETH", precision = 18)

    private val chains = mapOf("pay" to chain(input), "receive" to chain(output))

    private val currency = mock(Currency::class.java).also { whenever(it.code).thenReturn("USD") }

    @Test
    fun `pending header shows the estimated output and its historical fiat without a second estimate prefix`() {
        val record = record(receive = SwapHistoryReceive.Estimated(BigDecimal("0.6148")))
        val prices = mapOf(request(output) to token(output, "3380"))

        val amount = formatter.amount(record, chains, prices)

        assertEquals("≈ 0.6148 ETH", amount.token)
        assertEquals("USD 2078.0240", amount.fiat)
    }

    @Test
    fun `completed header uses the actual amount and credit sign but confirmed zero stays unsigned`() {
        val received = record(receive = SwapHistoryReceive.Received(BigDecimal("0.6151")), status = SwapHistoryRecord.Status.COMPLETED)
        val zero = record(receive = SwapHistoryReceive.Received(BigDecimal.ZERO), status = SwapHistoryRecord.Status.COMPLETED)
        val prices = mapOf(request(output) to token(output, "3380"))

        assertEquals("+0.6151 ETH", formatter.amount(received, chains, prices).token)
        assertEquals("USD 2079.0380", formatter.amount(received, chains, prices).fiat)
        assertEquals("0 ETH", formatter.amount(zero, chains, prices).token)
        assertEquals("USD 0", formatter.amount(zero, chains, prices).fiat)
    }

    @Test
    fun `missing final amount cannot be replaced by a quoted payout`() {
        for (status in listOf(SwapHistoryRecord.Status.COMPLETED, SwapHistoryRecord.Status.REFUNDED)) {
            val record = record(receive = SwapHistoryReceive.Unknown, status = status)
            val amount = formatter.amount(record, chains, emptyMap())

            assertEquals("—", amount.token)
            assertNull(amount.fiat)
        }
    }

    @Test
    fun `mixed route refund uses the last deposit asset for both amount and fiat`() {
        val intermediate = createHistoryAsset(id = FullChainAssetId(chainId = "intermediate", assetId = 2), symbol = "USDC", precision = 6)
        val step = mock(SwapHistoryStep.ExchangerA::class.java)
        whenever(step.assetIn).thenReturn(intermediate)
        val record = record(receive = SwapHistoryReceive.Refunded(BigDecimal("2.5")), status = SwapHistoryRecord.Status.REFUNDED)
        whenever(record.steps).thenReturn(listOf(step))
        val chains = chains + ("intermediate" to chain(intermediate))
        val prices = mapOf(request(intermediate) to token(intermediate, "1"))

        val amount = formatter.amount(record, chains, prices)

        assertEquals("+2.5 USDC", amount.token)
        assertEquals("USD 2.5", amount.fiat)
        assertEquals(setOf(request(input), request(output), request(intermediate)), formatter.requests(record, chains).toSet())
    }

    @Test
    fun `unavailable metadata and prices preserve token quantities without inventing fiat`() {
        val record = record(receive = SwapHistoryReceive.Estimated(BigDecimal("0.6")))

        val amount = formatter.amount(record, emptyMap(), emptyMap())

        assertEquals("≈ 0.6 Unknown token", amount.token)
        assertNull(amount.fiat)
        assertEquals(emptyList<SwapHistoryPriceSource.Request>(), formatter.requests(record, emptyMap()))
        whenever(record.createdAt).thenReturn(null)
        assertEquals(emptyList<SwapHistoryPriceSource.Request>(), formatter.requests(record, chains))
    }

    @Test
    fun `historical price requests include saved step fees and deduplicate assets at creation time`() {
        val fee = createHistoryAsset(id = FullChainAssetId(chainId = "fee", assetId = 4), symbol = "FEE", precision = 12)
        val record = feeRecord(
            networkFee(input, BigInteger.ONE),
            networkFee(fee, BigInteger.TEN),
        )

        val requests = formatter.requests(record, chains + ("fee" to chain(fee)))

        assertEquals(listOf(request(input), request(output), request(fee)), requests)
    }

    @Test
    fun `one estimated fiat fee totals every saved step and asset`() {
        val record = feeRecord(
            networkFee(input, BigInteger.valueOf(40_000_000)),
            networkFee(input, BigInteger.valueOf(8_000_000)),
            networkFee(output, BigInteger.TEN.pow(18)),
        )
        val prices = mapOf(request(input) to token(input, "4"), request(output) to token(output, "2"))

        val fee = requireNotNull(formatter.fee(record, prices))

        assertEquals(0, BigDecimal("2.0192").compareTo(fee.title.toString().removePrefix("≈ USD ").toBigDecimal()))
        assertNull(fee.subtitle)
    }

    @Test
    fun `actual fees remove the estimate prefix and an estimated component keeps it on the total`() {
        val actual = networkFee(input, BigInteger.valueOf(40_000_000)).copy(isEstimated = false)
        val estimate = networkFee(input, BigInteger.valueOf(8_000_000))
        val prices = mapOf(request(input) to token(input, "4"))

        val exact = requireNotNull(formatter.fee(feeRecord(actual, estimate.copy(isEstimated = false)), prices))
        val mixed = requireNotNull(formatter.fee(feeRecord(actual, estimate), prices))

        assertFalse(exact.title.toString().startsWith("≈"))
        assertTrue(mixed.title.toString().startsWith("≈ USD "))
        assertEquals(0, BigDecimal("0.0192").compareTo(exact.title.toString().removePrefix("USD ").toBigDecimal()))
        assertEquals(0, BigDecimal("0.0192").compareTo(mixed.title.toString().removePrefix("≈ USD ").toBigDecimal()))
        assertEquals("—", requireNotNull(formatter.fee(feeRecord(actual), emptyMap())).title)
    }

    @Test
    fun `actual zero fee is known and formatted without an estimate prefix`() {
        val actual = networkFee(input, BigInteger.ZERO).copy(isEstimated = false)
        val prices = mapOf(request(input) to token(input, "4"))

        val fee = requireNotNull(formatter.fee(feeRecord(actual), prices))

        assertEquals(0, BigDecimal.ZERO.compareTo(fee.title.toString().removePrefix("USD ").toBigDecimal()))
    }

    @Test
    fun `fee row remains unavailable when any saved fee price is missing`() {
        val record = feeRecord(networkFee(input, BigInteger.ONE), networkFee(output, BigInteger.ONE))
        val prices = mapOf(request(input) to token(input, "4"))

        assertEquals("—", requireNotNull(formatter.fee(record, prices)).title)
        assertEquals("—", requireNotNull(formatter.fee(record.copy(createdAt = null), prices)).title)
    }

    @Test
    fun `no saved fees omits the row and saved zero is a known fee`() {
        assertNull(formatter.fee(feeRecord(), emptyMap()))
        val record = feeRecord(networkFee(input, BigInteger.ZERO))
        val prices = mapOf(request(input) to token(input, "4"))

        val title = requireNotNull(formatter.fee(record, prices)).title.toString()
        assertEquals(0, BigDecimal.ZERO.compareTo(title.removePrefix("≈ USD ").toBigDecimal()))
    }

    @Test
    fun `cards preserve the shared amounts and fiat but remove the credit sign and color the received amount`() {
        val record = record(receive = SwapHistoryReceive.Received(BigDecimal("0.6151")), status = SwapHistoryRecord.Status.COMPLETED)
        val inputModel = card("500 DOT", "~USD 2095")
        val outputModel = card("0.6151 ETH", "~USD 2079.03")
        whenever(
            assetsFormatter.format(
                record = record,
                chains = chains,
                payToken = null,
                receiveToken = null,
                receivedSign = AmountSign.NONE,
            )
        ).thenReturn(SwapAssetsView.Model(assetIn = inputModel, assetOut = outputModel))

        val assets = requireNotNull(formatter.assets(record, chains, emptyMap()))

        assertEquals(inputModel.amount, assets.assetIn.amount)
        assertEquals(outputModel.amount, assets.assetOut.amount)
        assertEquals(R.color.text_positive, assets.assetOut.amountTextColorRes)
        assertEquals(48, assets.assetOut.iconSizeDp)
        assertEquals(16, assets.assetOut.networkIconSizeDp)
        assertEquals(1, assets.assetOut.iconInsetDp)
        verify(assetsFormatter).format(record = record, chains = chains, payToken = null, receiveToken = null, receivedSign = AmountSign.NONE)
    }

    private fun record(
        receive: SwapHistoryReceive,
        status: SwapHistoryRecord.Status = SwapHistoryRecord.Status.PENDING,
    ): SwapHistoryRecord {
        val record = mock(SwapHistoryRecord::class.java)
        whenever(record.assetIn).thenReturn(input.id)
        whenever(record.assetOut).thenReturn(output.id)
        whenever(record.pay).thenReturn(SwapHistoryPay.Paid(BigDecimal("500")))
        whenever(record.receive).thenReturn(receive)
        whenever(record.status).thenReturn(status)
        whenever(record.createdAt).thenReturn(5000L)
        whenever(record.steps).thenReturn(emptyList())
        return record
    }

    private fun feeRecord(vararg fees: SwapHistoryStep.NetworkFee) = SwapHistoryRecord(
        id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap"),
        amountIn = BigDecimal.ONE,
        estimatedAmountOut = BigDecimal.TEN,
        createdAt = 5000,
        steps = fees.map { fee ->
            SwapHistoryStep.OnChain(
                route = listOf(
                    SwapHistoryStep.RouteEdge(
                        exchangeType = SwapExchangeType.HYDRATION,
                        assetIn = input,
                        assetOut = output,
                        poolId = null,
                    )
                ),
                execution = null,
                networkFees = listOf(fee),
            )
        }.ifEmpty {
            listOf(
                SwapHistoryStep.ExchangerA(
                    route = listOf(
                        SwapHistoryStep.RouteEdge(
                            exchangeType = SwapExchangeType.EXCHANGER_A,
                            assetIn = input,
                            assetOut = output,
                            poolId = null,
                        )
                    ),
                    attempts = emptyList(),
                )
            )
        },
    )

    private fun networkFee(asset: SwapHistoryStep.Asset, amount: BigInteger) = SwapHistoryStep.NetworkFee(
        type = AtomicOperationFeeDisplayData.SwapFeeType.NETWORK,
        amount = ChainAssetIdWithAmount(chainAssetId = asset.id, amount = amount),
    )

    private fun chain(asset: SwapHistoryStep.Asset): Chain {
        val chain = mock(Chain::class.java)
        whenever(chain.assetsById).thenReturn(mapOf(asset.id.assetId to asset.chainAsset!!))
        return chain
    }

    private fun request(asset: SwapHistoryStep.Asset) = SwapHistoryPriceSource.Request(asset = asset.chainAsset!!, timestampMillis = 5000)

    private fun token(asset: SwapHistoryStep.Asset, rate: String): HistoricalToken {
        return HistoricalToken(
            currency = currency,
            coinRate = HistoricalCoinRate(timestamp = 5, rate = BigDecimal(rate)),
            configuration = asset.chainAsset!!,
        )
    }

    private fun card(token: String, fiat: String) = SwapAssetView.Model(
        assetIcon = Icon.FromDrawableRes(res = 1),
        amount = AmountModel(token = token, fiat = fiat),
    )
}
