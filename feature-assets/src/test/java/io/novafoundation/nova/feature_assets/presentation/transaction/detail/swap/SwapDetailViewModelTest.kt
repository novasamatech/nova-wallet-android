package io.novafoundation.nova.feature_assets.presentation.transaction.detail.swap

import android.graphics.drawable.Drawable
import android.util.Log
import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.common.address.AddressIconGenerator
import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.domain.filterLoaded
import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.mixin.retry.RealRetryMixinFactory
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.CopyValueMixin
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.common.utils.asTokenSymbol
import io.novafoundation.nova.common.view.bottomSheet.description.DescriptionBottomSheetLauncher
import io.novafoundation.nova.feature_account_api.presenatation.account.wallet.WalletUiUseCase
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_assets.R
import io.novafoundation.nova.feature_assets.presentation.AssetsRouter
import io.novafoundation.nova.feature_assets.presentation.model.ChainAssetWithAmountParcelModel
import io.novafoundation.nova.feature_assets.presentation.model.OperationParcelizeModel
import io.novafoundation.nova.feature_assets.presentation.model.OperationStatusAppearance
import io.novafoundation.nova.feature_currency_api.domain.model.Currency
import io.novafoundation.nova.feature_swap_api.presentation.formatters.SwapRateFormatter
import io.novafoundation.nova.feature_swap_api.presentation.history.SwapHistoryDetailsModel
import io.novafoundation.nova.feature_swap_api.presentation.history.SwapHistoryDetailsProvider
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapDirectionParcel
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_wallet_api.domain.ArbitraryTokenUseCase
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalToken
import io.novafoundation.nova.feature_wallet_api.domain.model.PricedAmount
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.AmountFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.AmountConfig
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.model.AssetPayload
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.any
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.`when`
import org.mockito.Mockito.anyInt
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import java.io.IOException
import java.math.BigInteger
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class SwapDetailViewModelTest {

    private val router = mock(AssetsRouter::class.java)

    private val addressIconGenerator = mock(AddressIconGenerator::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val externalActions = mock(ExternalActions.Presentation::class.java)

    private val arbitraryTokenUseCase = mock(ArbitraryTokenUseCase::class.java)

    private val walletUiUseCase = mock(WalletUiUseCase::class.java)

    private val swapRateFormatter = mock(SwapRateFormatter::class.java)

    private val descriptionBottomSheetLauncher = mock(DescriptionBottomSheetLauncher::class.java)

    private val resourceManager = mock(ResourceManager::class.java)

    private val retryMixinFactory = RealRetryMixinFactory(resourceManager)

    private val assetIconProvider = mock(AssetIconProvider::class.java)

    private val amountFormatter = mock(AmountFormatter::class.java)

    private val detailsProvider = mock(SwapHistoryDetailsProvider::class.java)

    private val copyValueMixin = mock(CopyValueMixin::class.java)

    private val payload = SwapDetailPayload.Saved(metaAccountId = 42, operationId = "operation")

    @Before
    fun setup() {
        ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()
            override fun isMainThread() = true
        })
        `when`(resourceManager.getString(R.string.fragment_swap_main_settings_details_title)).thenReturn("Details")
        `when`(resourceManager.getString(R.string.transaction_status_completed)).thenReturn("Completed")
        `when`(resourceManager.getString(R.string.common_error_general_title)).thenReturn("Error")
        `when`(resourceManager.getString(R.string.common_undefined_error_message)).thenReturn("Please retry")
    }

    @After
    fun teardown() {
        ArchTaskExecutor.getInstance().setDelegate(null)
        Dispatchers.resetMain()
    }

    @Test
    fun `saved details use captured wallet after restoration and release the source when hidden`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val source = MutableStateFlow<SwapHistoryDetailsModel?>(null)
        `when`(detailsProvider.observeDetails(payload.metaAccountId, payload.operationId)).thenReturn(source)
        val firstViewModel = viewModel()
        val restoredViewModel = viewModel()
        try {
            val states = mutableListOf<ExtendedLoadingState<SwapDetailModel?>>()
            val firstScreen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { firstViewModel.details.collect(states::add) }
            runCurrent()
            assertTrue(states.last() is ExtendedLoadingState.Loaded)
            assertNull((states.last() as ExtendedLoadingState.Loaded).data)
            val support = SwapHistoryDetailsModel.Support(R.string.swap_external_contact_support, "https://example.org/support")
            val amount = AmountModel("5 DOT", null)
            source.value = SwapHistoryDetailsModel("Pending", null, emptyList(), support, amount, null)
            runCurrent()
            val screen = requireNotNull((states.last() as ExtendedLoadingState.Loaded).data)
            assertEquals("Pending", screen.status)
            assertEquals(amount, screen.amount)
            requireNotNull(screen.button).onClick()
            verify(externalActions).showBrowser(support.url)
            assertEquals(1, source.subscriptionCount.value)
            firstScreen.cancelAndJoin()
            runCurrent()
            assertEquals(0, source.subscriptionCount.value)

            val restoredScreen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { restoredViewModel.details.collect() }
            runCurrent()
            verify(detailsProvider, times(2)).observeDetails(42, "operation")
            assertEquals(1, source.subscriptionCount.value)
            restoredScreen.cancelAndJoin()
            runCurrent()
            assertEquals(0, source.subscriptionCount.value)
            verifyNoInteractions(arbitraryTokenUseCase, chainRegistry, amountFormatter, assetIconProvider, walletUiUseCase, router)
        } finally {
            firstViewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
            restoredViewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `failed saved read offers retry for the same wallet and operation`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val failure = flow<SwapHistoryDetailsModel?> { throw IOException("unavailable") }
        val source = MutableStateFlow<SwapHistoryDetailsModel?>(null)
        `when`(detailsProvider.observeDetails(payload.metaAccountId, payload.operationId)).thenReturn(failure, source)
        val viewModel = viewModel()
        try {
            mockStatic(Log::class.java).use {
                val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.details.collect() }
                runCurrent()
                val retry = requireNotNull(viewModel.retryEvent.value).peekContent()
                retry.onRetry()
                runCurrent()
                verify(detailsProvider, times(2)).observeDetails(42, "operation")
                assertEquals(1, source.subscriptionCount.value)
                screen.cancelAndJoin()
                runCurrent()
                assertEquals(0, source.subscriptionCount.value)
                verifyNoInteractions(arbitraryTokenUseCase, chainRegistry, walletUiUseCase, router)
            }
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `indexed details preserve repeat amounts and known fields when output metadata is missing`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val assetIn = chainAsset("origin")
        val assetOut = chainAsset("destination")
        val originChain = chain("origin", assetIn)
        val destinationChain = chain("destination", assetOut)
        val currency = mock(Currency::class.java)
        val inputToken = HistoricalToken(currency, coinRate = null, configuration = assetIn)
        val outputToken = HistoricalToken(currency, coinRate = null, configuration = assetOut)
        val addressIcon = mock(Drawable::class.java)
        val historicalAmountFormatter = TestAmountFormatter()
        `when`(chainRegistry.chainsById).thenReturn(MutableStateFlow(mapOf("origin" to originChain, "destination" to destinationChain)))
        `when`(chainRegistry.getChain("origin")).thenReturn(originChain)
        `when`(chainRegistry.getChain("destination")).thenReturn(destinationChain)
        `when`(walletUiUseCase.selectedWalletUiFlow()).thenReturn(emptyFlow())
        `when`(arbitraryTokenUseCase.historicalToken(assetIn, 1000.milliseconds)).thenReturn(inputToken)
        `when`(arbitraryTokenUseCase.historicalToken(assetOut, 1000.milliseconds)).thenReturn(outputToken)
        `when`(swapRateFormatter.format(any(), any(), any())).thenReturn("rate")
        `when`(addressIconGenerator.createAddressIcon(any(), anyInt(), anyInt())).thenReturn(addressIcon)
        val models = mutableListOf<SwapDetailViewModel>()
        try {
            for (specifiedIn in listOf(true, false)) {
                val operation = indexedOperation(specifiedIn)
                val model = viewModel(SwapDetailPayload.Indexed(operation), historicalAmountFormatter)
                models += model
                val screen = requireNotNull(model.details.filterLoaded().first { it?.assetIn != null && it.assetOut != null })
                assertEquals("rate", screen.rate)
                assertEquals("Completed", screen.status)
                assertEquals(R.string.swap_repeat_operation, screen.button?.label)
                requireNotNull(screen.button).onClick()
            }
            val settings = ArgumentCaptor.forClass(SwapSettingsPayload::class.java)
            verify(router, times(2)).openSwapTab(settings.capture())
            val pay = settings.allValues[0] as SwapSettingsPayload.RepeatOperation
            val receive = settings.allValues[1] as SwapSettingsPayload.RepeatOperation
            assertEquals(SwapDirectionParcel.SPECIFIED_IN, pay.direction)
            assertEquals(BigInteger("123456789012345"), pay.amount)
            assertEquals(SwapDirectionParcel.SPECIFIED_OUT, receive.direction)
            assertEquals(BigInteger("987654321098765"), receive.amount)
            assertEquals("origin", receive.assetIn.chainId)
            assertEquals("destination", receive.assetOut.chainId)
            `when`(destinationChain.assetsById).thenReturn(emptyMap())
            val indexed = indexedOperation(specifiedIn = true)
            val historical = viewModel(SwapDetailPayload.Indexed(indexed), historicalAmountFormatter)
            models += historical
            val partial = requireNotNull(historical.details.filterLoaded().first { it?.assetIn != null })
            assertEquals("hash", partial.hash)
            assertEquals("Completed", partial.status)
            assertEquals("amount", partial.amount?.token)
            assertNull(partial.assetOut)
            assertEquals(R.string.swap_repeat_operation, partial.button?.label)
            verifyNoInteractions(detailsProvider)
        } finally {
            models.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() }
        }
    }

    private fun indexedOperation(specifiedIn: Boolean) = OperationParcelizeModel.Swap(
        amountIsAssetIn = specifiedIn,
        timeMillis = 1000,
        amountIn = ChainAssetWithAmountParcelModel(AssetPayload("origin", 0), BigInteger("123456789012345")),
        amountOut = ChainAssetWithAmountParcelModel(AssetPayload("destination", 0), BigInteger("987654321098765")),
        amountFee = ChainAssetWithAmountParcelModel(AssetPayload("origin", 0), BigInteger.TEN),
        originAddress = "0x1111111111111111111111111111111111111111",
        transactionHash = "hash",
        statusAppearance = OperationStatusAppearance.COMPLETED,
    )

    private fun chainAsset(chainId: String) = Chain.Asset(
        icon = null,
        id = 0,
        priceId = null,
        chainId = chainId,
        symbol = "TOKEN".asTokenSymbol(),
        precision = 10.asPrecision(),
        buyProviders = emptyMap(),
        sellProviders = emptyMap(),
        staking = emptyList(),
        type = Chain.Asset.Type.Native,
        source = Chain.Asset.Source.DEFAULT,
        name = "Token",
    )

    private fun chain(id: String, asset: Chain.Asset) = mock(Chain::class.java).also {
        `when`(it.id).thenReturn(id)
        `when`(it.isEthereumBased).thenReturn(true)
        `when`(it.name).thenReturn(id)
        `when`(it.assetsById).thenReturn(mapOf(asset.id to asset))
    }

    private class TestAmountFormatter : AmountFormatter {

        override fun formatAmountToAmountModel(pricedAmount: PricedAmount, token: TokenSymbol, config: AmountConfig) = AmountModel("amount", null)
    }

    private fun viewModel(
        payload: SwapDetailPayload = this.payload,
        amountFormatter: AmountFormatter = this.amountFormatter,
    ) = SwapDetailViewModel(
        router = router,
        addressIconGenerator = addressIconGenerator,
        chainRegistry = chainRegistry,
        externalActions = externalActions,
        arbitraryTokenUseCase = arbitraryTokenUseCase,
        walletUiUseCase = walletUiUseCase,
        swapRateFormatter = swapRateFormatter,
        descriptionBottomSheetLauncher = descriptionBottomSheetLauncher,
        resourceManager = resourceManager,
        assetIconProvider = assetIconProvider,
        payload = payload,
        amountFormatter = amountFormatter,
        detailsProvider = detailsProvider,
        copyValueMixin = copyValueMixin,
        retryMixinFactory = retryMixinFactory,
    )
}
