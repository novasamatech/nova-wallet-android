package io.novafoundation.nova.feature_swap_impl.presentation.history

import io.novafoundation.nova.common.resources.ResourceManager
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock
import io.novafoundation.nova.test_shared.whenever

class SwapHistoryFormatterTest {

    private val resourceManager = mock(ResourceManager::class.java) { call ->
        when (call.method.name) {
            "getString" -> when (call.arguments[0]) {
                R.string.swap_history_unknown_token -> "Unknown token"
                R.string.swap_history_estimated_amount -> "≈ ${call.arguments[1]}"
                else -> call.arguments[0].toString()
            }
            "formatDateTime" -> call.arguments[0].toString()
            else -> null
        }
    }

    private val tokenFormatter = object : TokenFormatter {
        override fun formatToken(amount: BigDecimal, token: TokenSymbol, config: TokenConfig): CharSequence {
            return "${config.tokenAmountSign.signSymbol}$amount ${token.value}"
        }
    }

    private val formatter = SwapHistoryFormatter(tokenFormatter, resourceManager)

    @Test
    fun `pending row shows its input amount without claiming the estimate was paid out`() {
        val pending = record(receive = SwapHistoryReceive.Estimated(BigDecimal("2.5")), status = SwapHistoryRecord.Status.PENDING)
        val item = formatter.format(pending, emptyMap())

        assertEquals("≈ 10 Unknown token", item.amount)
        assertNull(item.date)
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

        assertEquals("+2.1 Unknown token", formatter.format(completed, emptyMap()).amount)
        assertEquals("+9.7 Unknown token", formatter.format(refunded, emptyMap()).amount)
    }

    @Test
    fun `missing final amounts stay unavailable instead of reusing the estimate or input`() {
        val completed = record(receive = SwapHistoryReceive.Unknown, status = SwapHistoryRecord.Status.COMPLETED)
        val refunded = record(receive = SwapHistoryReceive.Unknown, status = SwapHistoryRecord.Status.REFUNDED)

        assertEquals("—", formatter.format(completed, emptyMap()).amount)
        assertEquals("—", formatter.format(refunded, emptyMap()).amount)
    }

    private fun record(receive: SwapHistoryReceive, status: SwapHistoryRecord.Status): SwapHistoryRecord {
        val record = mock(SwapHistoryRecord::class.java)
        whenever(record.id).thenReturn(SwapHistoryItemId(metaAccountId = 7, swapId = "review"))
        whenever(record.assetIn).thenReturn(FullChainAssetId(chainId = "pay", assetId = 0))
        whenever(record.assetOut).thenReturn(FullChainAssetId(chainId = "receive", assetId = 0))
        whenever(record.pay).thenReturn(SwapHistoryPay.Estimated(BigDecimal.TEN))
        whenever(record.receive).thenReturn(receive)
        whenever(record.status).thenReturn(status)
        whenever(record.createdAt).thenReturn(null)
        return record
    }
}
