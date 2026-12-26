package io.novafoundation.nova.feature_swap_impl.presentation.route

import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_currency_api.domain.model.Currency
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationDisplayData
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationFeeDisplayData.SwapFeeType
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.presentation.formatters.SwapRateFormatter
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.data.SwapHistoryPriceSource
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryInteractor
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryPay
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution
import io.novafoundation.nova.feature_swap_impl.domain.history.createHistoryAsset
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapFeePrices
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapInteractor
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapHistoryBreakdown
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapHistoryBreakdownProvider
import io.novafoundation.nova.feature_swap_impl.presentation.route.model.SwapRouteItemModel
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetIdWithAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.FiatAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalCoinRate
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalToken
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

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

    private val historyInteractor = mock(SwapHistoryInteractor::class.java)

    private val priceSource = mock(SwapHistoryPriceSource::class.java)

    private val provider = SwapHistoryBreakdownProvider(
        historyInteractor = historyInteractor,
        chainRegistry = chainRegistry,
        priceSource = priceSource,
    )

    private val payId = FullChainAssetId(chainId = "pay", assetId = 0)

    private val receiveId = FullChainAssetId(chainId = "receive", assetId = 0)

    private val input = createHistoryAsset(id = payId, symbol = "PAY", precision = 0).chainAsset!!

    private val output = createHistoryAsset(id = receiveId, symbol = "OUT", precision = 0).chainAsset!!

    private val payAsset = SwapHistoryStep.Asset(id = payId, chainAsset = input)

    private val receiveAsset = SwapHistoryStep.Asset(id = receiveId, chainAsset = output)

    private val source = createHistoryAsset(id = FullChainAssetId(chainId = "origin", assetId = 0), symbol = "PAY", precision = 2)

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

    @Test
    fun `saved transfer and provider use receipts and the original payout address without a quote`() = runTest {
        prepare()
        val transfer = SwapHistoryStep.OnChain(
            route = listOf(edge(SwapExchangeType.CROSS_CHAIN, source, payAsset)),
            execution = SwapStepExecution(
                chainId = "origin",
                createdAt = 1L,
                signedHash = "signed",
                blockHash = "block",
                state = SwapStepExecution.State.Completed(receivedAmountInPlanks = 500.toBigInteger()),
                actualSpentAmountInPlanks = 50100.toBigInteger(),
            ),
            estimatedAmountInPlanks = 50500.toBigInteger(),
        )
        val record = history(transfer, providerStep(completedOrder()))
        whenever(historyInteractor.observeDetails(7, "swap")).thenReturn(flowOf(record))
        whenever(swapRateFormatter.format(BigDecimal("0.04"), input, output, isEstimate = false)).thenReturn("actual rate")

        val content = formatter.formatHistory(provider.observe(7, "swap").first())

        assertEquals(true, content.showProviderTerms)
        val rows = content.items
        assertEquals(listOf(0, 1, 2, 3), rows.map { it.id })
        assertEquals("501 PAY", (rows[0] as SwapRouteItemModel.Transfer).amount.amount)
        val deposit = rows[1] as SwapRouteItemModel.Transfer
        assertEquals("500 PAY", deposit.amount.amount)
        assertEquals("Fee: ≈ 1 PAY", deposit.detail)
        assertEquals("ChangeNOW", deposit.destinationChainName)
        assertEquals("actual rate", (rows[2] as SwapRouteItemModel.Swap).detail)
        val payout = rows[3] as SwapRouteItemModel.Transfer
        assertEquals("20 OUT", payout.amount.amount)
        assertEquals("historical-address", payout.fullRecipient)
        verifyNoInteractions(accountRepository, swapInteractor, priceSource)
    }

    @Test
    fun `a saved batch is one card and missing intermediate amounts are never filled with the overall quote`() = runTest {
        prepare()
        val first = createHistoryAsset(id = FullChainAssetId(chainId = "pay", assetId = 1), symbol = "IN", precision = 2)
        val middle = createHistoryAsset(id = FullChainAssetId(chainId = "pay", assetId = 2), symbol = "MID", precision = 0)
        val batch = SwapHistoryStep.OnChain(
            route = listOf(edge(SwapExchangeType.HYDRATION, first, middle), edge(SwapExchangeType.HYDRATION, middle, payAsset)),
            execution = null,
            estimatedAmountInPlanks = 50500.toBigInteger(),
            estimatedAmountOutPlanks = 502.toBigInteger(),
        )
        val order = providerStep().copy(estimatedAmountInPlanks = 500.toBigInteger())
        val chains = chainRegistry.chainsById.first()
        val planned = formatter.format(history(batch, order), chains, emptyMap())
        assertEquals(4, planned.size)
        val prefix = formatter.formatHistory(SwapHistoryBreakdown(record = history(batch, order), chains = chains, lastStep = 0, prices = emptyMap()))
        assertEquals(1, prefix.items.size)
        assertFalse(prefix.showProviderTerms)
        val remaining = formatter.format(history(batch, order), chains, emptyMap(), firstStep = 1)
        assertEquals(3, remaining.size)
        assertEquals("≈ 500 PAY", (remaining.first() as SwapRouteItemModel.Transfer).amount.amount)
        val swap = planned.first() as SwapRouteItemModel.Swap
        assertEquals("≈ 505 IN", swap.amountFrom.amount)
        assertEquals("≈ 502 PAY", swap.amountTo.amount)
        assertEquals("≈ 500 PAY", (planned[1] as SwapRouteItemModel.Transfer).amount.amount)
        assertEquals("≈ 21 OUT", (planned.last() as SwapRouteItemModel.Transfer).amount.amount)

        val older = history(batch.copy(estimatedAmountOutPlanks = null), providerStep())
        assertEquals(SwapHistoryPay.Unknown, older.stepPay(1))
        val rows = formatter.format(older, chains, emptyMap())
        assertEquals("— PAY", (rows[0] as SwapRouteItemModel.Swap).amountTo.amount)
        assertEquals("— PAY", (rows[1] as SwapRouteItemModel.Transfer).amount.amount)
        assertNull((rows[2] as SwapRouteItemModel.Swap).detail)
        assertNull((rows[3] as SwapRouteItemModel.Transfer).fullRecipient)
    }

    @Test
    fun `the first route already shows historical fiat without a transient token fee`() = runTest {
        prepare()
        val request = SwapHistoryPriceSource.Request(asset = input, timestampMillis = 1234L)
        val token = HistoricalToken(
            currency = mock(Currency::class.java),
            coinRate = HistoricalCoinRate(timestamp = 1L, rate = BigDecimal("0.02")),
            configuration = input,
        )
        val record = history(providerStep()).copy(createdAt = 1234L)
        whenever(historyInteractor.observeDetails(7, "swap")).thenReturn(flowOf(record))
        whenever(priceSource.observeResolved(listOf(request))).thenReturn(flowOf(mapOf(request to token)))

        val first = formatter.formatHistory(provider.observe(7, "swap").first())

        assertEquals("Fee: ≈ 0.02 USD", (first.items.first() as SwapRouteItemModel.Transfer).detail)
        verifyNoInteractions(swapInteractor)
    }

    @Test
    fun `route fee is exact only when all its components are actual with fiat and token fallback`() = runTest {
        prepare()
        val actual = SwapHistoryStep.NetworkFee(type = SwapFeeType.NETWORK, amount = payId.withAmount(BigInteger.ONE), isEstimated = false)
        val estimate = SwapHistoryStep.NetworkFee(type = SwapFeeType.CROSS_CHAIN, amount = payId.withAmount(BigInteger.TEN))
        val token = HistoricalToken(
            currency = mock(Currency::class.java),
            coinRate = HistoricalCoinRate(timestamp = 1L, rate = BigDecimal("0.02")),
            configuration = input,
        )
        val actualStep = providerStep(completedOrder()).copy(networkFees = listOf(actual, estimate.copy(isEstimated = false)))
        val mixedStep = actualStep.copy(networkFees = listOf(actual, estimate))
        val chains = chainRegistry.chainsById.first()
        val actualTokens = formatter.format(history(actualStep), chains, emptyMap()).first() as SwapRouteItemModel.Transfer
        val mixedTokens = formatter.format(history(mixedStep), chains, emptyMap()).first() as SwapRouteItemModel.Transfer
        val actualFiat = formatter.format(history(actualStep), chains, mapOf(payId to token)).first() as SwapRouteItemModel.Transfer
        val mixedFiat = formatter.format(history(mixedStep), chains, mapOf(payId to token)).first() as SwapRouteItemModel.Transfer

        assertEquals("Fee: 11 PAY", actualTokens.detail)
        assertEquals("Fee: ≈ 11 PAY", mixedTokens.detail)
        assertEquals("Fee: 0.02 USD", actualFiat.detail)
        assertEquals("Fee: ≈ 0.02 USD", mixedFiat.detail)
        verifyNoInteractions(swapInteractor)
    }

    @Test
    fun `a refund is never presented as a payout in the target asset`() = runTest {
        prepare()
        val refunded = completedOrder().copy(
            status = ExternalSwapExecution.Status.REFUNDED,
            actualReceiveAmount = null,
            refundAmount = BigDecimal("499"),
        )
        val rows = formatter.format(history(providerStep(refunded)), chainRegistry.chainsById.first(), emptyMap())

        assertEquals("— OUT", (rows.last() as SwapRouteItemModel.Transfer).amount.amount)
        assertNull((rows[1] as SwapRouteItemModel.Swap).detail)
    }

    private fun history(vararg steps: SwapHistoryStep) = SwapHistoryRecord(
        id = SwapHistoryItemId(metaAccountId = 7, swapId = "swap"),
        amountIn = BigDecimal("505"),
        estimatedAmountOut = BigDecimal("21"),
        createdAt = null,
        steps = steps.toList(),
    )

    private fun edge(type: SwapExchangeType, from: SwapHistoryStep.Asset, to: SwapHistoryStep.Asset) =
        SwapHistoryStep.RouteEdge(exchangeType = type, assetIn = from, assetOut = to, poolId = null)

    private fun providerStep(order: ExternalSwapExecution? = null) = SwapHistoryStep.ExchangerA(
        route = listOf(edge(SwapExchangeType.EXCHANGER_A, payAsset, receiveAsset)),
        attempts = listOfNotNull(
            order?.let {
                SwapHistoryStep.ExchangerA.OrderAttempt(
                    attemptIndex = 0,
                    key = OrderAttemptKey(metaAccountId = 7, attemptId = OrderAttemptId.fromString("attempt")),
                    state = ExternalSwapHistoryState.Created(it),
                )
            }
        ),
        networkFees = listOf(SwapHistoryStep.NetworkFee(type = SwapFeeType.NETWORK, amount = payId.withAmount(BigInteger.ONE))),
    )

    private fun completedOrder() = ExternalSwapExecution(
        orderId = "order",
        payAsset = payId,
        receiveAsset = receiveId,
        payAmount = BigDecimal("510"),
        expectedReceiveAmount = BigDecimal("22"),
        actualPayAmount = BigDecimal("500"),
        actualReceiveAmount = BigDecimal("20"),
        refundAmount = null,
        depositAddress = "deposit",
        payoutAddress = "historical-address",
        refundAddress = "refund",
        signedHash = "hash",
        depositTxHash = null,
        payoutTxHash = null,
        refundTxHash = null,
        status = ExternalSwapExecution.Status.COMPLETED,
        pollAfterSeconds = null,
        updatedAt = null,
        depositState = ExternalSwapExecution.DepositState.ProviderConfirmed,
    )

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
