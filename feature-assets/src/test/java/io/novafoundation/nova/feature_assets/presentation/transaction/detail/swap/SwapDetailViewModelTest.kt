package io.novafoundation.nova.feature_assets.presentation.transaction.detail.swap

import android.graphics.drawable.Drawable
import android.util.Log
import io.novafoundation.nova.common.utils.CopyValueMixin
import kotlinx.coroutines.CompletableDeferred
import org.mockito.Mockito.verifyNoInteractions
import io.novafoundation.nova.common.mixin.retry.RetryMixin
import io.novafoundation.nova.common.mixin.retry.RealRetryMixinFactory
import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.test_shared.whenever
import io.novafoundation.nova.test_shared.thenThrowUnsafe
import org.junit.Assert.assertNull
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mockStatic
import java.io.IOException
import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.lifecycle.asFlow
import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.common.address.AddressIconGenerator
import io.novafoundation.nova.common.domain.filterLoaded
import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.resources.ResourceManager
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
import io.novafoundation.nova.test_shared.eq
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.anyInt
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import java.math.BigInteger
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class SwapDetailViewModelTest {

    private val copyValueMixin = mock(CopyValueMixin::class.java)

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

    private val historicalAmountFormatter = TestAmountFormatter()

    private val assetIconProvider = mock(AssetIconProvider::class.java)

    @Before
    fun setup() {
        ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()
            override fun isMainThread() = true
        })
        whenever(resourceManager.getString(R.string.fragment_swap_main_settings_details_title)).thenReturn("Details")
        whenever(resourceManager.getString(R.string.transaction_status_completed)).thenReturn("Completed")
        whenever(resourceManager.getString(R.string.common_error_general_title)).thenReturn("Error")
        whenever(resourceManager.getString(R.string.common_undefined_error_message)).thenReturn("Please retry")
    }

    @After
    fun teardown() {
        ArchTaskExecutor.getInstance().setDelegate(null)
        Dispatchers.resetMain()
    }

    @Test
    fun `asset details preserve original amounts rate fee and repeat direction`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        prepareMetadata()
        val models = mutableListOf<SwapDetailViewModel>()
        try {
            for (specifiedIn in listOf(true, false)) {
                val operation = indexedOperation(specifiedIn)
                val model = viewModel(SwapDetailPayload(operation), historicalAmountFormatter)
                models += model
                assertEquals("rate", model.rate.first { it != null })
                assertEquals("amount", requireNotNull(model.amountModel.filterLoaded().first()).token)
                assertEquals("amount", requireNotNull(model.feeModel.filterLoaded().first()).token)
                assertEquals(operation, model.operation)
                model.repeatOperationClicked()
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
        } finally {
            models.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() }
        }
    }

    @Test
    fun `missing output and fee metadata preserves known details and repeat`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        prepareMetadata(missingOutput = true)
        val operation = indexedOperation(specifiedIn = true, feeAsset = AssetPayload("destination", 0))
        val model = viewModel(SwapDetailPayload(operation), historicalAmountFormatter)
        try {
            assertEquals("amount", requireNotNull(model.amountModel.filterLoaded().first()).token)
            assertEquals("amount", requireNotNull(model.assets.first { it.assetIn != null }.assetIn).amount.token)
            assertNull(model.feeModel.filterLoaded().first())
            assertNull(model.rate.first())
            assertNull(model.assets.first().assetOut)
            assertEquals("hash", model.operation.transactionHash)
            assertEquals(OperationStatusAppearance.COMPLETED, model.operation.statusAppearance)
            model.repeatOperationClicked()
            verify(router).openSwapTab(any())
            assertNull(model.retryEvent.value)
        } finally {
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `missing selected-side metadata emits absence instead of keeping amount loading`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        prepareMetadata(missingOutput = true)
        val model = viewModel(SwapDetailPayload(indexedOperation(specifiedIn = false)), historicalAmountFormatter)
        try {
            assertNull(model.amountModel.filterLoaded().first())
            val assets = model.assets.first { it.assetIn != null }
            assertEquals("amount", requireNotNull(assets.assetIn).amount.token)
            assertNull(assets.assetOut)
            assertEquals("hash", model.operation.transactionHash)
        } finally {
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `failed historical read reports error and retry restores fee`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val inputToken = prepareMetadata()
        whenever(arbitraryTokenUseCase.historicalToken(inputToken.configuration, 1000.milliseconds))
            .thenThrowUnsafe(IOException("unavailable"))
        val mainThreadRetryFactory = MainThreadRetryMixinFactory(retryMixinFactory)
        mockStatic(Log::class.java).use {
            val model = viewModel(SwapDetailPayload(indexedOperation(true)), historicalAmountFormatter, mainThreadRetryFactory)
            try {
                model.feeModel.first { it is ExtendedLoadingState.Error }
                val retry = model.retryEvent.asFlow().first().peekContent()
                doReturn(inputToken).`when`(arbitraryTokenUseCase).historicalToken(inputToken.configuration, 1000.milliseconds)
                retry.onRetry()
                assertEquals("amount", requireNotNull(model.feeModel.filterLoaded().first()).token)
            } finally {
                model.viewModelScope.coroutineContext.job.cancelAndJoin()
            }
        }
    }

    @Test
    fun `loaded input remains visible while output read is suspended`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        prepareMetadata()
        val gate = CompletableDeferred<Unit>()
        val pendingTokenUseCase = object : ArbitraryTokenUseCase by arbitraryTokenUseCase {
            override suspend fun historicalToken(chainAsset: Chain.Asset, at: kotlin.time.Duration): HistoricalToken {
                if (chainAsset.chainId == "destination") gate.await()
                return arbitraryTokenUseCase.historicalToken(chainAsset, at)
            }
        }
        val model = viewModel(SwapDetailPayload(indexedOperation(true)), historicalAmountFormatter, tokenUseCase = pendingTokenUseCase)
        try {
            val partial = model.assets.first { it.assetIn != null }
            assertNull(partial.assetOut)
            assertEquals("amount", requireNotNull(model.amountModel.filterLoaded().first()).token)
            gate.complete(Unit)
            model.assets.first { it.assetOut != null }
        } finally {
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `removed origin chain keeps output and copies saved transaction values`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        prepareMetadata(missingOrigin = true)
        val operation = indexedOperation(false)
        val model = viewModel(SwapDetailPayload(operation), historicalAmountFormatter)
        try {
            assertNull(model.originAddressModelFlow.first())
            assertEquals("amount", requireNotNull(model.amountModel.filterLoaded().first()).token)
            val partial = model.assets.first { it.assetOut != null }
            assertNull(partial.assetIn)
            model.transactionHashClicked().join()
            model.originAddressClicked().join()
            verify(copyValueMixin).copyValue("hash")
            verify(copyValueMixin).copyValue(operation.originAddress)
            verifyNoInteractions(externalActions)
        } finally {
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    private suspend fun prepareMetadata(missingOutput: Boolean = false, missingOrigin: Boolean = false): HistoricalToken {
        val assetIn = chainAsset("origin")
        val assetOut = chainAsset("destination")
        val originChain = chain("origin", assetIn)
        val destinationChain = chain("destination", assetOut)
        if (missingOutput) whenever(destinationChain.assetsById).thenReturn(emptyMap())
        val currency = mock(Currency::class.java)
        val inputToken = HistoricalToken(currency, coinRate = null, configuration = assetIn)
        val outputToken = HistoricalToken(currency, coinRate = null, configuration = assetOut)
        val addressIcon = mock(Drawable::class.java)
        val chains = buildMap {
            if (!missingOrigin) put("origin", originChain)
            put("destination", destinationChain)
        }
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(chains))
        whenever(chainRegistry.getChain("origin")).thenReturn(originChain)
        whenever(chainRegistry.getChain("destination")).thenReturn(destinationChain)
        whenever(walletUiUseCase.selectedWalletUiFlow()).thenReturn(emptyFlow())
        whenever(arbitraryTokenUseCase.historicalToken(assetIn, 1000.milliseconds)).thenReturn(inputToken)
        whenever(arbitraryTokenUseCase.historicalToken(assetOut, 1000.milliseconds)).thenReturn(outputToken)
        whenever(swapRateFormatter.format(any(), any(), any(), isEstimate = eq(true))).thenReturn("rate")
        whenever(addressIconGenerator.createAddressIcon(any(), anyInt(), anyInt())).thenReturn(addressIcon)
        return inputToken
    }

    private fun indexedOperation(
        specifiedIn: Boolean,
        feeAsset: AssetPayload = AssetPayload("origin", 0),
        hash: String? = "hash",
    ) = OperationParcelizeModel.Swap(
        amountIsAssetIn = specifiedIn,
        timeMillis = 1000,
        amountIn = ChainAssetWithAmountParcelModel(AssetPayload("origin", 0), BigInteger("123456789012345")),
        amountOut = ChainAssetWithAmountParcelModel(AssetPayload("destination", 0), BigInteger("987654321098765")),
        amountFee = ChainAssetWithAmountParcelModel(feeAsset, BigInteger.TEN),
        originAddress = "0x1111111111111111111111111111111111111111",
        transactionHash = hash,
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
        whenever(it.id).thenReturn(id)
        whenever(it.isEthereumBased).thenReturn(true)
        whenever(it.name).thenReturn(id)
        whenever(it.assetsById).thenReturn(mapOf(asset.id to asset))
    }

    // Android static mocks are thread-local; keep the real retry implementation on the test main dispatcher.
    private class MainThreadRetryMixinFactory(private val delegateFactory: RetryMixin.Factory) : RetryMixin.Factory {

        override fun create(readContext: String, onCancel: (() -> Unit)?): RetryMixin {
            val delegate = delegateFactory.create(readContext, onCancel)
            return object : RetryMixin by delegate {
                override fun <T, R> observe(source: () -> Flow<T>, transform: (Flow<T>) -> Flow<R>): Flow<R> {
                    return delegate.observe(source, transform).flowOn(Dispatchers.Main)
                }
            }
        }
    }

    private class TestAmountFormatter : AmountFormatter {

        override fun formatAmountToAmountModel(pricedAmount: PricedAmount, token: TokenSymbol, config: AmountConfig) = AmountModel("amount", null)
    }

    private fun viewModel(
        payload: SwapDetailPayload,
        amountFormatter: AmountFormatter,
        retryFactory: RetryMixin.Factory = retryMixinFactory,
        tokenUseCase: ArbitraryTokenUseCase = arbitraryTokenUseCase,
    ) = SwapDetailViewModel(
        router = router,
        addressIconGenerator = addressIconGenerator,
        chainRegistry = chainRegistry,
        externalActions = externalActions,
        arbitraryTokenUseCase = tokenUseCase,
        walletUiUseCase = walletUiUseCase,
        swapRateFormatter = swapRateFormatter,
        descriptionBottomSheetLauncher = descriptionBottomSheetLauncher,
        resourceManager = resourceManager,
        assetIconProvider = assetIconProvider,
        payload = payload,
        amountFormatter = amountFormatter,
        copyValueMixin = copyValueMixin,
        retryMixinFactory = retryFactory,
    )
}
