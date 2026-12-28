package io.novafoundation.nova.feature_swap_impl.presentation.fee

import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.common.domain.dataOrNull
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFeeBase
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationDisplayData
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationFeeDisplayData
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationFeeDisplayData.SwapFeeComponentDisplay
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationFeeDisplayData.SwapFeeType
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.fee.AtomicSwapOperationFee
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapInteractor
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapFeePrices
import org.mockito.Mockito.verify
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.common.fee.SwapFeeFormatter
import io.novafoundation.nova.common.mixin.retry.RealRetryMixinFactory
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapBreakdownLoader
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapBreakdownPayload
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapHistoryBreakdownProvider
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationPayloadMapper
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.FiatFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapState
import io.novafoundation.nova.feature_swap_impl.presentation.fee.model.SwapSegmentFeeModel
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetIdWithAmount
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_currency_api.domain.model.Currency
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_impl.data.SwapHistoryPriceSource
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.history.createHistoryAsset
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapHistoryBreakdown
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalCoinRate
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalToken
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.RealAmountFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.FiatConfig
import io.novafoundation.nova.test_shared.whenever
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.mockito.Mockito.verifyNoInteractions
import java.math.BigDecimal
import java.math.BigInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock

@OptIn(ExperimentalCoroutinesApi::class)
class SwapFeeViewModelTest {

    private val swapInteractor = mock(SwapInteractor::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val operationMapper = mock(SwapOperationPayloadMapper::class.java)

    private val asset = mock(Chain.Asset::class.java)

    private val amount = ChainAssetIdWithAmount(chainAssetId = FullChainAssetId(chainId = "hub", assetId = 0), amount = BigInteger.TEN)

    private val tokenFormatter = object : TokenFormatter {
        override fun formatToken(amount: BigDecimal, token: TokenSymbol, config: TokenConfig): CharSequence = "$amount ${token.value}"
    }

    private val resourceManager = mock(ResourceManager::class.java) { call ->
        if (call.arguments.first() == R.string.swap_history_estimated_amount) "≈ ${call.arguments[1]}" else call.arguments.first().toString()
    }

    private val fiatFormatter = object : FiatFormatter {
        override fun formatFiat(fiatAmount: BigDecimal, currency: Currency, config: FiatConfig): CharSequence = "USD $fiatAmount"
    }

    private val amountFormatter = RealAmountFormatter(tokenFormatter = tokenFormatter, fiatFormatter = fiatFormatter)

    private val swapFeeFormatter = SwapFeeFormatter(swapInteractor = swapInteractor, fiatFormatter = fiatFormatter)

    private val selectedAccountUseCase = mock(SelectedAccountUseCase::class.java)

    private val historyProvider = mock(SwapHistoryBreakdownProvider::class.java)

    private val retryMixinFactory = RealRetryMixinFactory(resourceManager)

    private val router = mock(SwapRouter::class.java)

    private val formatter = SwapFeeDetailsFormatter(
        swapInteractor = swapInteractor,
        chainRegistry = chainRegistry,
        resourceManager = resourceManager,
        amountFormatter = amountFormatter,
        tokenFormatter = tokenFormatter,
        fiatFormatter = fiatFormatter,
        swapFeeFormatter = swapFeeFormatter,
    )

    @Test
    fun `a direct ChangeNOW fee is one deposit transfer with one network fee`() = runTest {
        val exchange = AtomicOperationDisplayData.Exchange(from = amount, to = amount, providerName = "ChangeNOW")
        withViewModel(listOf(segment(exchange, 48))) { models ->
            assertEquals(1, models.size)
            assertEquals(R.string.swap_route_segment_transfer_title.toString(), models.single().operation.label)
            assertEquals(listOf("Polkadot", "ChangeNOW"), models.single().operation.swapRoute.stops.map { it.name })
            assertEquals(1, models.single().feeComponents.size)
            val fee = models.single().feeComponents.single().individualFees.single()
            assertEquals("0.0048 DOT", fee.title)
            assertNull(fee.subtitle)
        }
    }

    @Test
    fun `mixed network fees retain each executable operation including the final deposit once`() = runTest {
        val swap = AtomicOperationDisplayData.Swap(from = amount, to = amount)
        val transfer = AtomicOperationDisplayData.Transfer(from = amount.chainAssetId, to = amount.chainAssetId, amount = amount.amount)
        val exchange = AtomicOperationDisplayData.Exchange(from = amount, to = amount, providerName = "ChangeNOW")
        withViewModel(listOf(segment(swap, 11), segment(transfer, 22), segment(exchange, 48))) { models ->
            assertEquals(3, models.size)
            assertEquals(listOf("0.0011 DOT", "0.0022 DOT", "0.0048 DOT"), models.map { it.feeComponents.single().individualFees.single().title })
            assertEquals("ChangeNOW", models.last().operation.swapRoute.stops.last().name)
        }
    }

    @Test
    fun `history includes transfer delivery and provider deposit once at historical prices without a new quote`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val origin = createHistoryAsset(id = FullChainAssetId(chainId = "origin", assetId = 0), symbol = "HDX", precision = 2)
        val hub = createHistoryAsset(id = amount.chainAssetId, symbol = "DOT", precision = 4)
        val destination = createHistoryAsset(id = FullChainAssetId(chainId = "destination", assetId = 0), symbol = "TAO", precision = 9)
        val transfer = SwapHistoryStep.OnChain(
            route = listOf(SwapHistoryStep.RouteEdge(exchangeType = SwapExchangeType.CROSS_CHAIN, assetIn = origin, assetOut = hub, poolId = null)),
            execution = null,
            networkFees = listOf(
                SwapHistoryStep.NetworkFee(type = SwapFeeType.NETWORK, amount = origin.id.withAmount(38.toBigInteger())),
                SwapHistoryStep.NetworkFee(type = SwapFeeType.CROSS_CHAIN, amount = hub.id.withAmount(8.toBigInteger())),
            ),
        )
        val deposit = SwapHistoryStep.ExchangerA(
            route = listOf(SwapHistoryStep.RouteEdge(exchangeType = SwapExchangeType.EXCHANGER_A, assetIn = hub, assetOut = destination, poolId = null)),
            attempts = emptyList(),
            networkFees = listOf(SwapHistoryStep.NetworkFee(type = SwapFeeType.NETWORK, amount = hub.id.withAmount(9.toBigInteger()))),
        )
        val record = SwapHistoryRecord(
            id = SwapHistoryItemId(metaAccountId = 7, swapId = "saved"),
            amountIn = BigDecimal.ONE,
            estimatedAmountOut = BigDecimal.TEN,
            createdAt = 1000L,
            steps = listOf(transfer, deposit),
        )
        val currency = mock(Currency::class.java)
        val chains = mapOf("origin" to chain("Hydration", origin), "hub" to chain("Polkadot", hub))
        val prices = mapOf(price(origin, currency, "0.01"), price(hub, currency, "1"))
        val breakdown = SwapHistoryBreakdown(record = record, chains = chains, prices = prices)
        val account = mock(MetaAccount::class.java)
        whenever(account.id).thenReturn(7L)
        whenever(selectedAccountUseCase.selectedMetaAccountFlow()).thenReturn(MutableStateFlow(account))
        whenever(historyProvider.observe(7, "saved")).thenReturn(flowOf(breakdown))
        val viewModel = viewModel(SwapBreakdownPayload.History(swapId = "saved"))
        try {
            val fees = requireNotNull(viewModel.fees.first { it.dataOrNull != null }.dataOrNull)
            assertEquals("≈ USD 0.0055", fees.total)
            val paths = fees.segments.map { segment -> segment.operation.swapRoute.stops.map { it.name } }
            assertEquals(listOf(listOf("Hydration", "Polkadot"), listOf("Polkadot", "ChangeNOW")), paths)
            val components = fees.segments.flatMap { it.feeComponents }
            val labels = listOf(R.string.network_fee, R.string.wallet_send_cross_chain_fee, R.string.network_fee)
            assertEquals(labels.map(Int::toString), components.map { it.label })
            assertEquals(listOf("≈ 0.38 HDX", "≈ 0.0008 DOT", "≈ 0.0009 DOT"), components.map { it.individualFees.single().title })
            assertEquals(listOf("USD 0.0038", "USD 0.0008", "USD 0.0009"), components.map { it.individualFees.single().subtitle })

            val offline = formatter.formatHistory(SwapHistoryBreakdown(record = record, chains = chains, prices = emptyMap()))
            assertEquals("—", offline.total)
            assertEquals("≈ 0.0009 DOT", offline.segments.last().feeComponents.single().individualFees.single().title)
            verifyNoInteractions(swapInteractor, operationMapper)
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `paid fees lose the estimate prefix individually and only a fully paid total loses it`() {
        val origin = createHistoryAsset(id = FullChainAssetId(chainId = "origin", assetId = 0), symbol = "DOT", precision = 2)
        val actual = SwapHistoryStep.NetworkFee(type = SwapFeeType.NETWORK, amount = origin.id.withAmount(11.toBigInteger()), isEstimated = false)
        val estimate = SwapHistoryStep.NetworkFee(type = SwapFeeType.CROSS_CHAIN, amount = origin.id.withAmount(22.toBigInteger()))
        val step = SwapHistoryStep.OnChain(
            route = listOf(SwapHistoryStep.RouteEdge(exchangeType = SwapExchangeType.CROSS_CHAIN, assetIn = origin, assetOut = origin, poolId = null)),
            execution = null,
            networkFees = listOf(actual, estimate),
        )
        val record = SwapHistoryRecord(
            id = SwapHistoryItemId(metaAccountId = 7, swapId = "saved"),
            amountIn = BigDecimal.ONE,
            estimatedAmountOut = BigDecimal.ONE,
            createdAt = 1000L,
            steps = listOf(step),
        )
        val currency = mock(Currency::class.java)
        val chains = mapOf("origin" to chain("Polkadot", origin))
        val prices = mapOf(price(origin, currency, "1"))
        val mixed = formatter.formatHistory(SwapHistoryBreakdown(record = record, chains = chains, prices = prices))
        val paidStep = step.copy(networkFees = listOf(actual, estimate.copy(isEstimated = false)))
        val paidRecord = record.copy(steps = listOf(paidStep))
        val paid = formatter.formatHistory(SwapHistoryBreakdown(record = paidRecord, chains = chains, prices = prices))
        val offline = formatter.formatHistory(SwapHistoryBreakdown(record = paidRecord, chains = chains, prices = emptyMap()))

        val partial = record.copy(steps = listOf(paidStep, step))
        val remaining = formatter.formatHistory(SwapHistoryBreakdown(record = partial, firstStep = 1, chains = chains, prices = prices))
        assertEquals(1, remaining.segments.size)
        assertEquals("≈ USD 0.33", remaining.total)
        assertEquals("≈ USD 0.33", mixed.total)
        assertEquals(listOf("0.11 DOT", "≈ 0.22 DOT"), mixed.segments.single().feeComponents.flatMap { it.individualFees }.map { it.title })
        assertEquals("USD 0.33", paid.total)
        assertEquals(listOf("0.11 DOT", "0.22 DOT"), paid.segments.single().feeComponents.flatMap { it.individualFees }.map { it.title })
        assertEquals("—", offline.total)
        assertEquals(listOf("0.11 DOT", "0.22 DOT"), offline.segments.single().feeComponents.flatMap { it.individualFees }.map { it.title })
        verifyNoInteractions(swapInteractor, operationMapper)
    }

    private fun viewModel(payload: SwapBreakdownPayload): SwapFeeViewModel {
        val loader = SwapBreakdownLoader(
            payload = payload,
            operationMapper = operationMapper,
            historyProvider = historyProvider,
            selectedAccountUseCase = selectedAccountUseCase,
            retryMixinFactory = retryMixinFactory,
            router = router,
        )
        return SwapFeeViewModel(breakdownLoader = loader, formatter = formatter)
    }

    private fun chain(name: String, asset: SwapHistoryStep.Asset): Chain {
        val chain = mock(Chain::class.java)
        whenever(chain.name).thenReturn(name)
        whenever(chain.assetsById).thenReturn(mapOf(asset.id.assetId to requireNotNull(asset.chainAsset)))
        return chain
    }

    private fun price(asset: SwapHistoryStep.Asset, currency: Currency, rate: String): Pair<SwapHistoryPriceSource.Request, HistoricalToken> {
        val chainAsset = requireNotNull(asset.chainAsset)
        val request = SwapHistoryPriceSource.Request(asset = chainAsset, timestampMillis = 1000L)
        return request to HistoricalToken(
            currency = currency,
            coinRate = HistoricalCoinRate(timestamp = 1L, rate = BigDecimal(rate)),
            configuration = chainAsset,
        )
    }

    private suspend fun segment(display: AtomicOperationDisplayData, feeAmount: Long): SwapFee.SwapSegment {
        val operation = mock(AtomicSwapOperation::class.java)
        val fee = mock(AtomicSwapOperationFee::class.java)
        val netFlow = SwapFee.SwapSegment.SegmentNetFlow(amountIn = BigInteger.TEN, amountOut = BigInteger.TEN, amountOutMin = BigInteger.ONE)
        whenever(operation.constructDisplayData(netFlow)).thenReturn(display)
        whenever(fee.constructDisplayData()).thenReturn(
            AtomicOperationFeeDisplayData(
                components = listOf(
                    SwapFeeComponentDisplay(fees = listOf(SubstrateFeeBase(amount = BigInteger.valueOf(feeAmount), asset = asset)), type = SwapFeeType.NETWORK)
                ),
            )
        )
        return SwapFee.SwapSegment(fee = fee, operation = operation, netFlow = netFlow)
    }

    private suspend fun TestScope.withViewModel(
        segments: List<SwapFee.SwapSegment>,
        block: (List<SwapSegmentFeeModel>) -> Unit,
    ) {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val fee = mock(SwapFee::class.java)
        whenever(fee.segments).thenReturn(segments)
        val quote = mock(SwapQuote::class.java)
        val state = SwapState(quote = quote, fee = fee, slippage = Fraction.ZERO)
        val operation = mock(SwapOperationPayload::class.java)
        val prices = SwapFeePrices(tokens = emptyMap(), segments = List(segments.size) { null })
        whenever(swapInteractor.calculateFeePrices(fee)).thenReturn(prices)
        whenever(asset.chainId).thenReturn("hub")
        whenever(asset.id).thenReturn(0)
        whenever(asset.symbol).thenReturn(TokenSymbol("DOT"))
        whenever(asset.precision).thenReturn(4.asPrecision())
        val chain = mock(Chain::class.java)
        whenever(chain.name).thenReturn("Polkadot")
        whenever(chainRegistry.getChain("hub")).thenReturn(chain)
        val viewModel = viewModel(SwapBreakdownPayload.Operation(operation = operation))
        whenever(operationMapper.fromPayload(operation, viewModel.viewModelScope)).thenReturn(state)
        try {
            val fees = requireNotNull(viewModel.fees.first { it.dataOrNull != null }.dataOrNull)
            assertEquals("—", fees.total)
            block(fees.segments)
            verify(swapInteractor).calculateFeePrices(fee)
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }
}
