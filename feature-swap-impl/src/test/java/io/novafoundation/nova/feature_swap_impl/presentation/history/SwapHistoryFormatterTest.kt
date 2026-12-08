package io.novafoundation.nova.feature_swap_impl.presentation.history

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryEntry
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

class SwapHistoryFormatterTest {

    private val resourceManager = mock(ResourceManager::class.java) { call ->
        when (call.method.name) {
            "getString" -> when (call.arguments[0]) {
                R.string.swap_history_unknown_token -> "Unknown token"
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

    private val entry = SwapHistoryEntry(
        id = SwapHistoryItemId(7, "review"),
        createdAt = null,
        assetIn = FullChainAssetId("pay", 0),
        assetOut = FullChainAssetId("receive", 0),
        amountIn = BigDecimal.TEN,
        receive = SwapHistoryReceive.Estimated(BigDecimal("2.5")),
        status = SwapHistoryEntry.Status.PENDING,
    )

    @Test
    fun `pending row shows its input amount without claiming the estimate was paid out`() {
        val item = formatter.format(entry, emptyMap())

        assertEquals("10 Unknown token", item.amount)
        assertNull(item.date)
    }

    @Test
    fun `completed and refunded rows show the reported amounts`() {
        val completed = entry.copy(
            receive = SwapHistoryReceive.Received(BigDecimal("2.1")),
            status = SwapHistoryEntry.Status.COMPLETED,
        )
        val refunded = entry.copy(
            receive = SwapHistoryReceive.Refunded(BigDecimal("9.7")),
            status = SwapHistoryEntry.Status.REFUNDED,
        )

        assertEquals("+2.1 Unknown token", formatter.format(completed, emptyMap()).amount)
        assertEquals("+9.7 Unknown token", formatter.format(refunded, emptyMap()).amount)
    }

    @Test
    fun `missing final amounts stay unavailable instead of reusing the estimate or input`() {
        val completed = entry.copy(receive = SwapHistoryReceive.Unknown, status = SwapHistoryEntry.Status.COMPLETED)
        val refunded = entry.copy(receive = SwapHistoryReceive.Unknown, status = SwapHistoryEntry.Status.REFUNDED)

        assertEquals("—", formatter.format(completed, emptyMap()).amount)
        assertEquals("—", formatter.format(refunded, emptyMap()).amount)
    }
}
