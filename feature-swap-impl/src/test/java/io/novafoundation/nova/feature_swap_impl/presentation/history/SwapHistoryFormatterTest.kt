package io.novafoundation.nova.feature_swap_impl.presentation.history

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryPay
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigDecimal
import java.util.TimeZone
import io.novafoundation.nova.feature_currency_api.domain.model.Currency
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalCoinRate
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalToken
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.FiatConfig
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.FiatFormatter
import org.mockito.Mockito.mock
import io.novafoundation.nova.test_shared.whenever

class SwapHistoryFormatterTest {

    private val resourceManager = mock(ResourceManager::class.java) { call ->
        when (call.method.name) {
            "getString" -> when (call.arguments[0]) {
                R.string.transaction_history_fiat_with_time -> "${call.arguments[1]} at ${call.arguments[2]}"
                R.string.swap_history_unknown_token -> "Unknown token"
                R.string.swap_history_estimated_amount -> "≈ ${call.arguments[1]}"
                R.string.swap_simulation_status -> "Simulation · ${call.arguments[1]}"
                else -> call.arguments[0].toString()
            }
            "formatDateTime", "formatDate", "formatTime" -> call.arguments[0].toString()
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
            return "${currency.code} $fiatAmount"
        }
    }

    private val formatter = SwapHistoryFormatter(
        tokenFormatter = tokenFormatter,
        fiatFormatter = fiatFormatter,
        resourceManager = resourceManager,
    )

    @Test
    fun `pending row shows its input amount without claiming the estimate was paid out`() {
        val pending = record(receive = SwapHistoryReceive.Estimated(BigDecimal("2.5")), status = SwapHistoryRecord.Status.PENDING)
        val item = formatter.format(pending, emptyMap(), now = 0)

        assertEquals("≈ 10 Unknown token", item.amount)
        assertNull(item.date)
        assertEquals(SwapHistoryItemModel.Indicator.PENDING, item.indicator)
        assertEquals(R.color.text_primary, item.amountColor)
    }

    @Test
    fun `simulation remains visibly labelled in the history list`() {
        val simulated = record(receive = SwapHistoryReceive.Estimated(BigDecimal.ONE), status = SwapHistoryRecord.Status.PENDING)
        whenever(simulated.simulation).thenReturn(ChangeNowSimulation.COMPLETED)

        val item = formatter.format(simulated, emptyMap(), now = 0)

        assertEquals("Simulation · ${R.string.operations_swap_title}", item.title)
        assertEquals("Simulation · ${R.string.transaction_status_pending}", item.status)
    }

    @Test
    fun `completed and refunded rows show the reported amounts`() {
        val completed = record(
            receive = SwapHistoryReceive.Received(BigDecimal("2.1")),
            status = SwapHistoryRecord.Status.COMPLETED,
        )
        val refunded = record(
            receive = SwapHistoryReceive.Refunded(BigDecimal("9.7")),
            status = SwapHistoryRecord.Status.REFUNDED,
        )

        assertEquals("+2.1 Unknown token", formatter.format(completed, emptyMap(), now = 0).amount)
        assertEquals("+9.7 Unknown token", formatter.format(refunded, emptyMap(), now = 0).amount)
    }

    @Test
    fun `missing final amounts stay unavailable instead of reusing the estimate or input`() {
        val completed = record(receive = SwapHistoryReceive.Unknown, status = SwapHistoryRecord.Status.COMPLETED)
        val refunded = record(receive = SwapHistoryReceive.Unknown, status = SwapHistoryRecord.Status.REFUNDED)

        assertEquals("—", formatter.format(completed, emptyMap(), now = 0).amount)
        assertEquals("—", formatter.format(refunded, emptyMap(), now = 0).amount)
    }

    @Test
    fun `a confirmed zero is distinct from a missing payout and has no positive sign`() {
        val completed = record(receive = SwapHistoryReceive.Received(BigDecimal.ZERO), status = SwapHistoryRecord.Status.COMPLETED)
        val item = formatter.format(completed, emptyMap(), now = 0)

        assertEquals("0 Unknown token", item.amount)
        assertEquals(R.color.text_primary, item.amountColor)
        assertNull(item.indicator)
    }

    @Test
    fun `failed and expired swaps show the dimmed input with a failure icon`() {
        for (status in listOf(SwapHistoryRecord.Status.FAILED, SwapHistoryRecord.Status.EXPIRED)) {
            val record = record(receive = SwapHistoryReceive.Unknown, status = status)
            val item = formatter.format(record, emptyMap(), now = 0)

            assertEquals("≈ 10 Unknown token", item.amount)
            assertEquals(SwapHistoryItemModel.Indicator.FAILED, item.indicator)
            assertEquals(R.color.text_secondary, item.amountColor)
        }
    }

    @Test
    fun `mixed route refunds use the returned token and quantity for both columns`() {
        val refundAsset = mock(Chain.Asset::class.java)
        whenever(refundAsset.symbol).thenReturn(TokenSymbol("DOT"))
        val chain = mock(Chain::class.java)
        whenever(chain.assetsById).thenReturn(mapOf(2 to refundAsset))
        val chains = mapOf("deposit" to chain)
        val refundStep = mock(SwapHistoryStep.ExchangerA::class.java)
        val refundId = FullChainAssetId(chainId = "deposit", assetId = 2)
        whenever(refundStep.assetIn).thenReturn(SwapHistoryStep.Asset(id = refundId, chainAsset = refundAsset))
        val record = record(receive = SwapHistoryReceive.Refunded(BigDecimal("2.5")), status = SwapHistoryRecord.Status.REFUNDED)
        whenever(record.steps).thenReturn(listOf(refundStep))
        whenever(record.createdAt).thenReturn(5000L)
        val item = formatter.format(record, chains, now = 0)
        val request = requireNotNull(formatter.priceRequest(record, chains))

        assertEquals(refundAsset, request.asset)
        assertEquals(5000L, request.timestampMillis)
        assertEquals("+2.5 DOT", item.amount)
        assertEquals(R.color.text_positive, item.amountColor)
        assertNull(item.indicator)

        val currency = mock(Currency::class.java)
        whenever(currency.code).thenReturn("USD")
        val token = HistoricalToken(currency = currency, coinRate = null, configuration = refundAsset)
        assertEquals("5000", formatter.withFiat(item, record, token).date)
        val priced = token.copy(coinRate = HistoricalCoinRate(timestamp = 5, rate = BigDecimal.TEN))
        assertEquals("USD 25.0 at 5000", formatter.withFiat(item, record, priced).date)
    }

    @Test
    fun `date groups use local days order recent swaps first and retain unknown dates`() {
        val originalTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("GMT-08:00"))
        try {
            val early = item("early", 10 * 60 * 60 * 1000L)
            val late = item("late", 25 * 60 * 60 * 1000L)
            val nextDay = item("next", 34 * 60 * 60 * 1000L)
            val unknown = item("unknown", null)
            val grouped = formatter.group(listOf(unknown, early, nextDay, late))

            assertEquals(3, grouped.size)
            assertEquals(listOf("next", "late", "early", "unknown"), grouped.values.flatten().map { it.id.swapId })
            assertEquals(listOf(late, early), grouped.values.elementAt(1))
            assertNull(grouped.keys.last().startOfDay)
        } finally {
            TimeZone.setDefault(originalTimeZone)
        }
    }

    private fun item(id: String, createdAt: Long?) = SwapHistoryItemModel(
        id = SwapHistoryItemId(metaAccountId = 7, swapId = id),
        title = "Swap",
        amountColor = R.color.text_primary,
        indicator = SwapHistoryItemModel.Indicator.PENDING,
        pair = "pair",
        amount = "1",
        status = "Pending",
        date = null,
        createdAt = createdAt,
    )

    private fun record(receive: SwapHistoryReceive, status: SwapHistoryRecord.Status): SwapHistoryRecord {
        val record = mock(SwapHistoryRecord::class.java)
        whenever(record.id).thenReturn(SwapHistoryItemId(metaAccountId = 7, swapId = "review"))
        whenever(record.assetIn).thenReturn(FullChainAssetId(chainId = "pay", assetId = 0))
        whenever(record.assetOut).thenReturn(FullChainAssetId(chainId = "receive", assetId = 0))
        whenever(record.pay).thenReturn(SwapHistoryPay.Estimated(BigDecimal.TEN))
        whenever(record.receive).thenReturn(receive)
        whenever(record.status).thenReturn(status)
        whenever(record.simulation).thenReturn(ChangeNowSimulation.DISABLED)
        whenever(record.createdAt).thenReturn(null)
        whenever(record.steps).thenReturn(emptyList())
        return record
    }
}
