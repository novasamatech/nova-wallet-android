package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_api.presentation.formatters.SwapRateFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFormatter
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.toHistoryStatus
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.Status
import io.novafoundation.nova.feature_swap_impl.presentation.common.SwapExecutionTimeFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.execution.ExternalSwapExecutionFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Action
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TokenRepository
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.AmountFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.utils.asPrecision
import java.math.BigDecimal
import org.mockito.Mockito.`when`

class ExternalSwapDetailsFormatterTest {

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val resourceManager = mock(ResourceManager::class.java) { call -> call.arguments.first().toString() }

    private val tokenFormatter = mock(TokenFormatter::class.java) { call -> call.arguments.first().toString() }

    private val assetIconProvider = mock(AssetIconProvider::class.java)

    private val tokenRepository = mock(TokenRepository::class.java)

    private val amountFormatter = mock(AmountFormatter::class.java)

    private val swapRateFormatter = mock(SwapRateFormatter::class.java)

    private val executionTimeFormatter = SwapExecutionTimeFormatter(resourceManager)

    private val executionFormatter = ExternalSwapExecutionFormatter(
        chainRegistry = chainRegistry,
        assetIconProvider = assetIconProvider,
        tokenRepository = tokenRepository,
        amountFormatter = amountFormatter,
        tokenFormatter = tokenFormatter,
        swapRateFormatter = swapRateFormatter,
        executionTimeFormatter = executionTimeFormatter,
        resourceManager = resourceManager,
    )

    private val historyFormatter = SwapHistoryFormatter(tokenFormatter = tokenFormatter, resourceManager = resourceManager)

    private val formatter = ExternalSwapDetailsFormatter(
        tokenFormatter = tokenFormatter,
        assetIconProvider = assetIconProvider,
        resourceManager = resourceManager,
        executionFormatter = executionFormatter,
        historyFormatter = historyFormatter,
    )

    private val execution = ExternalSwapExecution(
        orderId = "exchange-id",
        payAsset = FullChainAssetId(chainId = "hub", assetId = 0),
        receiveAsset = FullChainAssetId(chainId = "bittensor", assetId = 0),
        payAmount = BigDecimal.TEN,
        expectedReceiveAmount = BigDecimal.ONE,
        actualPayAmount = null,
        actualReceiveAmount = null,
        refundAmount = null,
        depositAddress = "deposit-address",
        payoutAddress = "recipient-address",
        refundAddress = "refund-address",
        signedHash = "signed-hash",
        depositTxHash = "provider-deposit-hash",
        payoutTxHash = "payout-hash",
        refundTxHash = "refund-hash",
        status = Status.AWAITING_DEPOSIT,
        depositState = ExternalSwapExecution.DepositState.Submitted,
        pollAfterSeconds = null,
        updatedAt = null,
    )

    @Test
    fun `known assets share the existing cards with an estimated output and no current fiat`() {
        val hub = chain("hub", "DOT")
        val bittensor = chain("bittensor", "TAO")
        val chains = mapOf("hub" to hub, "bittensor" to bittensor)
        val pending = formatter.format(execution, chains)
        val pendingCards = requireNotNull(pending.assets)

        assertEquals("10", pendingCards.assetIn.amount.token)
        assertEquals("${R.string.swap_approximation_sign} 1", pendingCards.assetOut.amount.token)
        assertEquals(null, pendingCards.assetIn.amount.fiat)
        assertEquals(null, pendingCards.assetOut.amount.fiat)
        assertTrue(pending.rows.any { it.title == R.string.swap_history_estimated_receive })

        val completed = formatter.format(execution.copy(status = Status.COMPLETED), chains)
        assertEquals("—", requireNotNull(completed.assets).assetOut.amount.token)
        assertEquals("—", completed.amount.token)
    }

    @Test
    fun `simulated transactions stay copyable and simulated failures have no support link`() {
        val chains = mapOf("hub" to chain("hub", "DOT"), "bittensor" to chain("bittensor", "TAO"))
        val simulated = execution.copy(
            orderId = "simulated0123456789abcd",
            status = Status.FAILED,
            depositState = ExternalSwapExecution.DepositState.Simulated,
        )

        val model = formatter.format(simulated, chains)
        val transactionTitles = setOf(
            R.string.swap_history_deposit_transaction,
            R.string.swap_history_provider_deposit_transaction,
            R.string.swap_history_payout_transaction,
            R.string.swap_history_refund_transaction,
        )
        val transactions = model.rows.filter { it.title in transactionTitles }

        assertEquals(4, transactions.size)
        assertTrue(transactions.all { it.action is Action.Copy })
        assertEquals(null, model.support)
        assertEquals(R.string.swap_simulation_status.toString(), model.status)
        assertTrue(model.rows.single { it.title == R.string.swap_history_deposit_address }.action is Action.Copy)
    }

    private fun chain(id: String, symbol: String): Chain {
        val asset = Chain.Asset(
            icon = null,
            id = 0,
            priceId = null,
            chainId = id,
            symbol = TokenSymbol(symbol),
            precision = 12.asPrecision(),
            buyProviders = emptyMap(),
            sellProviders = emptyMap(),
            staking = emptyList(),
            type = Chain.Asset.Type.Native,
            source = Chain.Asset.Source.DEFAULT,
            name = symbol,
        )
        val chain = mock(Chain::class.java)
        `when`(chain.id).thenReturn(id)
        `when`(chain.name).thenReturn(id)
        `when`(chain.assetsById).thenReturn(mapOf(0 to asset))
        return chain
    }

    @Test
    fun `a saved request before deposit shows pay and estimate without claiming payment`() {
        val model = formatter.format(execution, emptyMap())

        assertTrue(model.rows.any { it.title == R.string.swap_field_asset_from_title })
        assertTrue(model.rows.any { it.title == R.string.swap_history_estimated_receive })
        assertFalse(model.rows.any { it.title == R.string.swap_history_paid })
        assertEquals("10", model.amount.token)
        assertEquals(null, model.amount.fiat)
        assertEquals(null, model.assets)
        assertTrue(model.rows.single { it.title == R.string.swap_history_deposit_transaction }.action is Action.Copy)
        assertEquals(null, model.support?.url)
    }

    @Test
    fun `terminal missing payout stays unknown while a known zero is an actual payout`() {
        val missing = formatter.format(execution.copy(status = Status.COMPLETED), emptyMap())
        val zero = formatter.format(execution.copy(status = Status.COMPLETED, actualReceiveAmount = BigDecimal.ZERO), emptyMap())

        assertEquals("—", missing.rows.single { it.title == R.string.swap_history_received }.value)
        assertFalse(missing.rows.any { it.title == R.string.swap_history_estimated_receive })
        assertEquals("0", zero.rows.single { it.title == R.string.swap_history_received }.value)
        assertEquals("—", missing.amount.token)
        assertEquals("0", zero.amount.token)
    }

    @Test
    fun `deposit payout and refund transactions retain their own networks without catalogue data`() {
        val hub = mock(Chain::class.java)
        val bittensor = mock(Chain::class.java)
        val model = formatter.format(
            execution.copy(status = Status.REFUNDED, refundAmount = BigDecimal.TEN),
            mapOf("hub" to hub, "bittensor" to bittensor),
        )
        val transactions = model.rows.mapNotNull { it.action as? Action.External }
            .filter { it.type is ExternalActions.Type.Extrinsic }

        assertEquals(listOf(hub, hub, bittensor, hub), transactions.map { it.chain })
        assertEquals(listOf("signed-hash", "provider-deposit-hash", "payout-hash", "refund-hash"), transactions.map { it.type.primaryValue })
        assertEquals("10", model.rows.single { it.title == R.string.swap_history_refund }.value)
        assertEquals("10", model.amount.token)
    }

    @Test
    fun `provider failure and hold retain support and copyable exchange identity`() {
        listOf(Status.FAILED, Status.ON_HOLD).forEach { status ->
            val model = formatter.format(execution.copy(status = status), emptyMap())
            val exchangeId = model.rows.single { it.title == R.string.swap_external_exchange_id }.action as Action.Copy

            assertEquals("https://support.changenow.io/hc/en-us/requests/new", model.support?.url)
            assertEquals("exchange-id", exchangeId.value)
            assertEquals(historyFormatter.status(execution.copy(status = status).toHistoryStatus()), model.status)
        }
    }
}
