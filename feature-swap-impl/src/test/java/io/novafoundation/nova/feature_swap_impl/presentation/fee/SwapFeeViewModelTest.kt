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
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapOperationLoader
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapState
import io.novafoundation.nova.feature_swap_impl.presentation.fee.model.SwapSegmentFeeModel
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetIdWithAmount
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.AmountFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.whenever
import java.math.BigDecimal
import java.math.BigInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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

    private val operationLoader = mock(SwapOperationLoader::class.java)

    private val asset = mock(Chain.Asset::class.java)

    private val amount = ChainAssetIdWithAmount(chainAssetId = FullChainAssetId(chainId = "hub", assetId = 0), amount = BigInteger.TEN)

    private val tokenFormatter = object : TokenFormatter {
        override fun formatToken(amount: BigDecimal, token: TokenSymbol, config: TokenConfig): CharSequence = "$amount ${token.value}"
    }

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
        whenever(operationLoader.state(any())).thenReturn(flowOf(state))
        val prices = SwapFeePrices(tokens = emptyMap(), segments = List(segments.size) { null })
        whenever(swapInteractor.calculateFeePrices(fee)).thenReturn(prices)
        val swapFeeFormatter = mock(SwapFeeFormatter::class.java)
        whenever(swapFeeFormatter.formatTotalFee(null)).thenReturn("—")
        whenever(asset.chainId).thenReturn("hub")
        whenever(asset.id).thenReturn(0)
        whenever(asset.symbol).thenReturn(TokenSymbol("DOT"))
        whenever(asset.precision).thenReturn(4.asPrecision())
        val chain = mock(Chain::class.java)
        whenever(chain.name).thenReturn("Polkadot")
        whenever(chainRegistry.getChain("hub")).thenReturn(chain)
        val resourceManager = mock(ResourceManager::class.java) { it.arguments.firstOrNull()?.toString() }
        val amountFormatter = mock(AmountFormatter::class.java)
        val router = mock(SwapRouter::class.java)
        val viewModel = SwapFeeViewModel(
            swapInteractor = swapInteractor,
            chainRegistry = chainRegistry,
            resourceManager = resourceManager,
            amountFormatter = amountFormatter,
            tokenFormatter = tokenFormatter,
            swapFeeFormatter = swapFeeFormatter,
            operationLoader = operationLoader,
            router = router,
        )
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
