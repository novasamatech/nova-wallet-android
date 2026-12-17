package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import android.graphics.drawable.Drawable
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.createHistoryAsset
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_swap_impl.presentation.execution.SwapExecutionRecipientFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionRecipient
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Action
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.whenever
import java.math.BigDecimal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

class SwapHistoryAccountsFormatterTest {

    private val accountRepository = mock(AccountRepository::class.java)

    private val recipientFormatter = mock(SwapExecutionRecipientFormatter::class.java)

    private val owner = mock(MetaAccount::class.java)

    private val inputChain = mock(Chain::class.java)

    private val outputChain = mock(Chain::class.java)

    private val inputAccountId = ByteArray(32) { 1 }

    private val outputAccountId = ByteArray(32) { 2 }

    private val icon = mock(Drawable::class.java)

    private val execution = mock(ExternalSwapExecution::class.java)

    private val inputAsset = createHistoryAsset(id = FullChainAssetId(chainId = "input", assetId = 0), symbol = "IN", precision = 12)

    private val outputAsset = createHistoryAsset(id = FullChainAssetId(chainId = "output", assetId = 0), symbol = "OUT", precision = 12)

    private val chains = mapOf("input" to inputChain, "output" to outputChain)

    private val formatter = SwapHistoryAccountsFormatter(
        accountRepository = accountRepository,
        recipientFormatter = recipientFormatter,
    )

    @Before
    fun setup() = runTest {
        whenever(accountRepository.getMetaAccount(7L)).thenReturn(owner)
        whenever(owner.name).thenReturn("Original wallet")
        whenever(inputChain.addressPrefix).thenReturn(42)
        whenever(outputChain.addressPrefix).thenReturn(0)
        whenever(owner.accountIdIn(inputChain)).thenReturn(inputAccountId)
        whenever(owner.accountIdIn(outputChain)).thenReturn(outputAccountId)
        whenever(execution.signingAddress).thenReturn("saved-signing-address")
        whenever(execution.payoutAddress).thenReturn("saved-payout-address")
        decorate("saved-signing-address", inputChain)
        decorate("saved-payout-address", outputChain)
        decorate(inputChain.addressOf(inputAccountId), inputChain)
        decorate(outputChain.addressOf(outputAccountId), outputChain)
    }

    @Test
    fun `direct order uses captured addresses and its historical wallet`() = runTest {
        val rows = formatter.format(record(externalStep()), chains)

        assertEquals(listOf(R.string.common_wallet, R.string.common_account, R.string.wallet_recipient), rows.map { it.title })
        assertEquals("Original wallet", rows[0].value)
        assertSame(icon, rows[1].icon)
        assertEquals("Wallet matching saved-payout-address", rows[2].value)
        assertEquals("Saved recipient network", rows[2].secondary)
        assertAddress(rows[1], "saved-signing-address", inputChain)
        assertAddress(rows[2], "saved-payout-address", outputChain)
        verify(accountRepository).getMetaAccount(7L)
    }

    @Test
    fun `mixed route account belongs to first on chain step`() = runTest {
        val prefix = SwapHistoryStep.OnChain(route = listOf(edge(SwapExchangeType.CROSS_CHAIN)), execution = null)
        val rows = formatter.format(record(prefix, externalStep(payAsset = outputAsset)), chains)

        val sourceAddress = inputChain.addressOf(inputAccountId)
        assertAddress(rows.single { it.title == R.string.common_account }, sourceAddress, inputChain)
        verify(recipientFormatter).format(metaAccountId = 7L, address = sourceAddress, chain = inputChain)
        assertAddress(rows.single { it.title == R.string.wallet_recipient }, "saved-payout-address", outputChain)
    }

    @Test
    fun `unavailable wallet retains saved addresses without an invented wallet name`() = runTest {
        whenever(accountRepository.getMetaAccount(7L)).thenThrow(IllegalStateException("Removed wallet"))

        val rows = formatter.format(record(externalStep()), chains)

        assertEquals(listOf(R.string.common_account, R.string.wallet_recipient), rows.map { it.title })
        assertAddress(rows[0], "saved-signing-address", inputChain)
        assertAddress(rows[1], "saved-payout-address", outputChain)
    }

    @Test
    fun `unavailable networks preserve full captured address copying`() = runTest {
        decorate("saved-signing-address", null)
        decorate("saved-payout-address", null)

        val rows = formatter.format(record(externalStep()), emptyMap())

        assertEquals("saved-signing-address", (rows[1].action as Action.Copy).value)
        assertEquals("saved-payout-address", (rows[2].action as Action.Copy).value)
    }

    @Test
    fun `on chain swap displays accounts on the input and output networks`() = runTest {
        val step = SwapHistoryStep.OnChain(route = listOf(edge(SwapExchangeType.HYDRATION)), execution = null)

        val rows = formatter.format(record(step), chains)

        assertAddress(rows[1], inputChain.addressOf(inputAccountId), inputChain)
        assertAddress(rows[2], outputChain.addressOf(outputAccountId), outputChain)
    }

    @Test
    fun `missing account does not create an empty address action`() = runTest {
        whenever(owner.accountIdIn(inputChain)).thenReturn(null)
        whenever(owner.accountIdIn(outputChain)).thenReturn(null)
        val step = SwapHistoryStep.OnChain(route = listOf(edge(SwapExchangeType.HYDRATION)), execution = null)

        val rows = formatter.format(record(step), chains)

        assertEquals(1, rows.size)
        assertEquals(R.string.common_wallet, rows.single().title)
    }

    @Test
    fun `cancellation of wallet resolution propagates`() = runTest {
        val cancellation = CancellationException("Left screen")
        whenever(accountRepository.getMetaAccount(7L)).thenThrow(cancellation)

        try {
            formatter.format(record(externalStep()), chains)
            fail("Expected cancellation")
        } catch (error: CancellationException) {
            assertSame(cancellation, error)
        }
    }

    private suspend fun decorate(address: String, chain: Chain?) {
        val recipient = SwapExecutionRecipient(
            address = address,
            primary = "Wallet matching $address",
            secondary = "Saved recipient network",
            icon = icon,
        )
        whenever(recipientFormatter.format(metaAccountId = 7L, address = address, chain = chain)).thenReturn(recipient)
    }

    private fun assertAddress(row: SwapHistoryDetailsModel.Row, address: String, chain: Chain) {
        val action = row.action as Action.External
        assertSame(chain, action.chain)
        assertTrue(action.type is ExternalActions.Type.Address)
        assertEquals(address, (action.type as ExternalActions.Type.Address).address)
    }

    private fun externalStep(payAsset: SwapHistoryStep.Asset = inputAsset): SwapHistoryStep.ExchangerA {
        val attempt = SwapHistoryStep.ExchangerA.OrderAttempt(
            attemptIndex = 0,
            key = OrderAttemptKey(metaAccountId = 7L, attemptId = OrderAttemptId.fromString("order-attempt")),
            state = ExternalSwapHistoryState.Created(execution = execution),
        )
        val route = listOf(edge(SwapExchangeType.EXCHANGER_A).copy(assetIn = payAsset))
        return SwapHistoryStep.ExchangerA(route = route, attempts = listOf(attempt))
    }

    private fun edge(type: SwapExchangeType) = SwapHistoryStep.RouteEdge(
        exchangeType = type,
        assetIn = inputAsset,
        assetOut = outputAsset,
        poolId = null,
    )

    private fun record(vararg steps: SwapHistoryStep) = SwapHistoryRecord(
        id = SwapHistoryItemId(metaAccountId = 7L, swapId = "swap"),
        amountIn = BigDecimal.ONE,
        estimatedAmountOut = BigDecimal.TEN,
        createdAt = 123L,
        steps = steps.toList(),
    )
}
