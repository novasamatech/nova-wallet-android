package io.novafoundation.nova.feature_swap_impl.presentation.route

import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_currency_api.domain.model.Currency
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationDisplayData
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.presentation.formatters.SwapRateFormatter
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.createHistoryAsset
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapInteractor
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapFeePrices
import io.novafoundation.nova.feature_swap_impl.presentation.route.model.SwapRouteItemModel
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetIdWithAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.FiatAmount
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.FiatFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.whenever
import java.math.BigDecimal
import java.math.BigInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

class SwapRouteDetailsFormatterTest {

    private val resourceManager = mock(ResourceManager::class.java) { call ->
        val id = call.arguments.first()
        val value = call.arguments.getOrNull(1)
        when (id) {
            R.string.swap_history_estimated_amount -> "≈ $value"
            R.string.swap_route_recipient -> "To $value"
            R.string.common_fee_with_label -> "Fee: $value"
            else -> id.toString()
        }
    }

    private val tokenFormatter = object : TokenFormatter {

        override fun formatToken(amount: BigDecimal, token: TokenSymbol, config: TokenConfig): CharSequence {
            return "${amount.stripTrailingZeros().toPlainString()} ${token.value}"
        }
    }

    private val fiatFormatter = mock(FiatFormatter::class.java) { "0.02 USD" }

    private val swapInteractor = mock(SwapInteractor::class.java)

    private val accountRepository = mock(AccountRepository::class.java)

    private val swapRateFormatter = mock(SwapRateFormatter::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val assetIconProvider = mock(AssetIconProvider::class.java)

    private val formatter = SwapRouteDetailsFormatter(
        tokenFormatter = tokenFormatter,
        fiatFormatter = fiatFormatter,
        swapInteractor = swapInteractor,
        accountRepository = accountRepository,
        swapRateFormatter = swapRateFormatter,
        chainRegistry = chainRegistry,
        assetIconProvider = assetIconProvider,
        resourceManager = resourceManager,
    )

    private val payId = FullChainAssetId(chainId = "pay", assetId = 0)

    private val receiveId = FullChainAssetId(chainId = "receive", assetId = 0)

    private val input = createHistoryAsset(id = payId, symbol = "PAY", precision = 0).chainAsset!!

    private val output = createHistoryAsset(id = receiveId, symbol = "OUT", precision = 0).chainAsset!!

    private val payChain = mock(Chain::class.java)

    private val receiveChain = mock(Chain::class.java)

    private val wallet = mock(MetaAccount::class.java)

    @Test
    fun `a direct provider segment has one deposit fee estimated exchange and payout to the operation wallet`() = runTest {
        prepare()
        val addressId = ByteArray(20) { 1 }
        whenever(wallet.accountIdIn(receiveChain)).thenReturn(addressId)
        val fee = fee(exchange())

        val rows = formatter.format(fee, metaAccountId = 7)

        assertEquals(listOf(0, 1, 2), rows.map { it.id })
        val deposit = rows[0] as SwapRouteItemModel.Transfer
        val swap = rows[1] as SwapRouteItemModel.Swap
        val payout = rows[2] as SwapRouteItemModel.Transfer
        assertEquals("500 PAY", deposit.amount.amount)
        assertEquals("Fee: 0.02 USD", deposit.detail)
        assertEquals("Pay network", deposit.originChainName)
        assertEquals("ChangeNOW", deposit.destinationChainName)
        assertEquals("≈ 20 OUT", swap.amountTo.amount)
        assertEquals("segment rate", swap.detail)
        assertEquals("≈ 20 OUT", payout.amount.amount)
        assertEquals("ChangeNOW", payout.originChainName)
        assertEquals("Receive network", payout.destinationChainName)
        assertEquals(receiveChain.addressOf(addressId), payout.fullRecipient)
        verify(accountRepository).getMetaAccount(7)
        verify(accountRepository, never()).getSelectedMetaAccount()
        verify(swapRateFormatter).format(BigDecimal("0.04"), input, output)
    }

    @Test
    fun `a mixed route preserves the preceding operation and uses the final segment amounts`() = runTest {
        prepare()
        val prefix = AtomicOperationDisplayData.Transfer(from = payId, to = receiveId, amount = BigInteger.valueOf(700))
        val rows = formatter.format(fee(prefix, exchange()), metaAccountId = 7)

        assertEquals(listOf(0, 1, 2, 3), rows.map { it.id })
        assertEquals("700 PAY", (rows[0] as SwapRouteItemModel.Transfer).amount.amount)
        assertEquals("500 PAY", (rows[1] as SwapRouteItemModel.Transfer).amount.amount)
        assertEquals("≈ 20 OUT", (rows[2] as SwapRouteItemModel.Swap).amountTo.amount)
        assertEquals("≈ 20 OUT", (rows[3] as SwapRouteItemModel.Transfer).amount.amount)
    }

    @Test
    fun `an unavailable receiving address is omitted and never replaced with another wallet`() = runTest {
        prepare()
        val payout = formatter.format(fee(exchange()), metaAccountId = 7).last() as SwapRouteItemModel.Transfer

        assertNull(payout.fullRecipient)
        assertNull(payout.detail)
        verify(accountRepository, never()).getSelectedMetaAccount()
    }

    private suspend fun prepare() {
        whenever(payChain.id).thenReturn("pay")
        whenever(receiveChain.id).thenReturn("receive")
        whenever(payChain.name).thenReturn("Pay network")
        whenever(receiveChain.name).thenReturn("Receive network")
        whenever(receiveChain.isEthereumBased).thenReturn(true)
        whenever(payChain.assetsById).thenReturn(mapOf(0 to input))
        whenever(receiveChain.assetsById).thenReturn(mapOf(0 to output))
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(mapOf("pay" to payChain, "receive" to receiveChain)))
        whenever(chainRegistry.getChain("receive")).thenReturn(receiveChain)
        whenever(accountRepository.getMetaAccount(7)).thenReturn(wallet)
        whenever(swapRateFormatter.format(BigDecimal("0.04"), input, output)).thenReturn("segment rate")
    }

    private fun exchange() = AtomicOperationDisplayData.Exchange(
        from = ChainAssetIdWithAmount(chainAssetId = payId, amount = BigInteger.valueOf(500)),
        to = ChainAssetIdWithAmount(chainAssetId = receiveId, amount = BigInteger.valueOf(20)),
        providerName = "ChangeNOW",
    )

    private suspend fun fee(vararg operations: AtomicOperationDisplayData): SwapFee {
        val fee = mock(SwapFee::class.java)
        val segments = operations.map { display ->
            val segment = mock(SwapFee.SwapSegment::class.java)
            val operation = mock(AtomicSwapOperation::class.java)
            val netFlow = mock(SwapFee.SwapSegment.SegmentNetFlow::class.java)
            whenever(segment.operation).thenReturn(operation)
            whenever(segment.netFlow).thenReturn(netFlow)
            whenever(operation.constructDisplayData(netFlow)).thenReturn(display)
            segment
        }
        whenever(fee.segments).thenReturn(segments)
        val currency = mock(Currency::class.java)
        val prices = List(segments.size) { FiatAmount(currency = currency, price = BigDecimal("0.02")) }
        whenever(swapInteractor.calculateFeePrices(fee)).thenReturn(SwapFeePrices(tokens = emptyMap(), segments = prices))
        return fee
    }
}
