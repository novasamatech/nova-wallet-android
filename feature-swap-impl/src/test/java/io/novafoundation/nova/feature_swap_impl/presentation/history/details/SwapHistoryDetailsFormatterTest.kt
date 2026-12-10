package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.feature_swap_impl.domain.history.createHistoryAsset
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigDecimal
import java.math.BigInteger
import org.junit.Assert.assertEquals
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.whenever
import org.junit.Test
import org.mockito.Mockito.mock

class SwapHistoryDetailsFormatterTest {

    private val resourceManager = mock(ResourceManager::class.java) { call ->
        when (call.method.name) {
            "getString" -> when (call.arguments[0]) {
                R.string.swap_history_pair -> "${call.arguments[1]} → ${call.arguments[2]}"
                R.string.swap_history_step -> "Step ${call.arguments[1]}: ${call.arguments[2]} → ${call.arguments[3]}"
                R.string.swap_history_estimated_amount -> "≈ ${call.arguments[1]}"
                else -> call.arguments[0].toString()
            }
            else -> null
        }
    }

    private val tokenFormatter = object : TokenFormatter {
        override fun formatToken(amount: BigDecimal, token: TokenSymbol, config: TokenConfig): CharSequence = "$amount ${token.value}"
    }

    private val historyFormatter = SwapHistoryFormatter(tokenFormatter = tokenFormatter, resourceManager = resourceManager)

    private val externalDetailsFormatter = mock(ExternalSwapDetailsFormatter::class.java)

    private val formatter = SwapHistoryDetailsFormatter(
        resourceManager = resourceManager,
        tokenFormatter = tokenFormatter,
        historyFormatter = historyFormatter,
        externalDetailsFormatter = externalDetailsFormatter,
    )

    private val assets = listOf("DOT", "HDX", "USDT").mapIndexed { index, symbol ->
        createHistoryAsset(id = FullChainAssetId(chainId = "chain", assetId = index), symbol = symbol, precision = 12)
    }

    private val chain = mock(Chain::class.java)

    private val chains = mapOf("chain" to chain)

    init {
        whenever(chain.assetsById).thenReturn(assets.associate { it.id.assetId to requireNotNull(it.chainAsset) })
    }

    @Test
    fun `batch renders one step with its internal route and one transaction`() {
        val batch = SwapHistoryStep.OnChain(route = listOf(edge("DOT", "HDX"), edge("HDX", "USDT")), execution = execution("hash"))

        val model = formatter.format(record(batch), chains)

        assertEquals("Step 1: DOT → HDX → USDT", model.rows.single { it.title == R.string.swap_route }.value)
        assertEquals("hash", model.rows.single { it.title == R.string.transaction_details_hash_title }.value)
    }

    @Test
    fun `two transactions render their hashes under their own steps`() {
        val first = SwapHistoryStep.OnChain(route = listOf(edge("DOT", "HDX")), execution = execution("first"))
        val second = SwapHistoryStep.OnChain(route = listOf(edge("HDX", "USDT")), execution = execution("second"))

        val model = formatter.format(record(first, second), chains)
        val rows = model.rows.filter { it.title == R.string.swap_route || it.title == R.string.transaction_details_hash_title }

        assertEquals(listOf("Step 1: DOT → HDX", "first", "Step 2: HDX → USDT", "second"), rows.map { it.value })
    }

    private fun record(vararg steps: SwapHistoryStep) = SwapHistoryRecord(
        id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap"),
        amountIn = BigDecimal.ONE,
        estimatedAmountOut = BigDecimal.TEN,
        createdAt = null,
        steps = steps.toList(),
    )

    private fun edge(from: String, to: String) = SwapHistoryStep.RouteEdge(
        exchangeType = SwapExchangeType.HYDRATION,
        assetIn = assets.single { it.chainAsset?.symbol?.value == from },
        assetOut = assets.single { it.chainAsset?.symbol?.value == to },
        poolId = null,
    )

    private fun execution(hash: String) = SwapStepExecution(
        chainId = "chain",
        createdAt = 1,
        signedHash = hash,
        blockHash = null,
        state = SwapStepExecution.State.Completed(BigInteger.TEN),
    )
}
