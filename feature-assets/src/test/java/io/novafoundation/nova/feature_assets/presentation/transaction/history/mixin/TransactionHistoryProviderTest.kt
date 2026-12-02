package io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin

import android.graphics.drawable.Drawable
import io.novafoundation.nova.common.data.model.DataPage
import io.novafoundation.nova.common.data.model.PageOffset
import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.common.utils.asTokenSymbol
import io.novafoundation.nova.feature_account_api.presenatation.account.AddressDisplayUseCase
import io.novafoundation.nova.feature_assets.domain.WalletInteractor
import io.novafoundation.nova.feature_assets.presentation.AssetsRouter
import io.novafoundation.nova.feature_assets.presentation.model.OperationModel
import io.novafoundation.nova.feature_assets.presentation.transaction.filter.HistoryFiltersProvider
import io.novafoundation.nova.feature_assets.presentation.transaction.filter.HistoryFiltersProviderFactory
import io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.TransactionHistoryUi.State.ListState
import io.novafoundation.nova.feature_currency_api.domain.interfaces.CurrencyRepository
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSource
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.AssetHistory
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TransactionFilter
import io.novafoundation.nova.feature_wallet_api.domain.model.Asset
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation
import io.novafoundation.nova.feature_wallet_api.domain.model.OperationsPageChange
import io.novafoundation.nova.feature_wallet_api.domain.model.Token
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.test_shared.whenever
import java.math.BigInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.anyInt
import org.mockito.Mockito.anyLong
import org.mockito.Mockito.mock

/**
 * Drives the provider the way the screen does: the cached first page is emitted by the interactor, and every
 * request for a later page is answered by the test, in the order the test chooses.
 */
class TransactionHistoryProviderTest {

    private val testDispatcher = StandardTestDispatcher()

    private val interactorDelegate = mock(WalletInteractor::class.java)

    private val router = mock(AssetsRouter::class.java)

    private val historyFiltersProviderFactory = mock(HistoryFiltersProviderFactory::class.java)

    private val historyFiltersProvider = mock(HistoryFiltersProvider::class.java)

    private val resourceManager = mock(ResourceManager::class.java)

    private val addressDisplayUseCase = mock(AddressDisplayUseCase::class.java)

    private val assetSourceRegistry = mock(AssetSourceRegistry::class.java)

    private val assetSource = mock(AssetSource::class.java)

    private val assetHistory = mock(AssetHistory::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val currencyRepository = mock(CurrencyRepository::class.java)

    private val assetIconProvider = mock(AssetIconProvider::class.java)

    private val chain = mock(Chain::class.java)

    private val asset = mock(Asset::class.java)

    private val token = mock(Token::class.java)

    private val chainAsset = Chain.Asset(
        icon = null,
        id = ASSET_ID,
        priceId = null,
        chainId = CHAIN_ID,
        symbol = "TKN".asTokenSymbol(),
        precision = 10.asPrecision(),
        buyProviders = emptyMap(),
        sellProviders = emptyMap(),
        staking = emptyList(),
        type = Chain.Asset.Type.Native,
        source = Chain.Asset.Source.DEFAULT,
        name = "Token"
    )

    private val allFilters = TransactionFilter.values().toSet()

    private val usedFilters = MutableStateFlow(allFilters)

    private val history = ControlledHistory(interactorDelegate, asset)

    private lateinit var provider: TransactionHistoryProvider

    @Before
    fun setup() = runBlocking<Unit> {
        whenever(chain.id).thenReturn(CHAIN_ID)
        whenever(chain.assetsById).thenReturn(mapOf(ASSET_ID to chainAsset))
        whenever(chainRegistry.getChain(CHAIN_ID)).thenReturn(chain)
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(mapOf(CHAIN_ID to chain)))

        whenever(assetSourceRegistry.sourceFor(chainAsset)).thenReturn(assetSource)
        whenever(assetSource.history).thenReturn(assetHistory)
        whenever(assetHistory.availableOperationFilters(chain, chainAsset)).thenReturn(allFilters)

        whenever(historyFiltersProviderFactory.get(any(), eq(CHAIN_ID), eq(ASSET_ID))).thenReturn(historyFiltersProvider)
        whenever(historyFiltersProvider.filtersFlow()).thenReturn(usedFilters)

        whenever(asset.token).thenReturn(token)
        whenever(addressDisplayUseCase.createIdentifier()).thenReturn(AddressDisplayUseCase.Identifier(emptyMap()))

        // What the rows are drawn with does not matter here: the tests read which rows are shown
        whenever(resourceManager.formatTime(anyLong())).thenReturn("time")
        whenever(resourceManager.getString(anyInt())).thenReturn("text")
        whenever(resourceManager.getString(anyInt(), any())).thenReturn("text")
        whenever(resourceManager.getDrawable(anyInt())).thenReturn(mock(Drawable::class.java))
    }

    @After
    fun tearDown() {
        provider.cancel()
    }

    @Test
    fun `late answer of an earlier request does not cut the list after the cached page arrives again`() = runTest(testDispatcher) {
        startProvider()

        history.cachedFirstPageArrives(rows(1..63), accountChanged = true)
        runCurrent()
        history.answerRequest(number = 1, DataPage(CURSOR_AFTER_SECOND_PAGE, rows(64..76)))
        runCurrent()

        history.cachedFirstPageArrives(rowsWithFees(1..63), accountChanged = false)
        runCurrent()
        history.answerRequest(number = 2, noMoreData())
        runCurrent()

        assertEquals(ids(1..63), shownIds())

        history.answerRequest(number = 3, DataPage(CURSOR_AFTER_SECOND_PAGE, rows(64..76)))
        runCurrent()
        history.answerRequest(number = 4, noMoreData())
        runCurrent()

        assertEquals(ids(1..76), shownIds())
        assertEquals(
            listOf(CURSOR_AFTER_FIRST_PAGE, CURSOR_AFTER_SECOND_PAGE, CURSOR_AFTER_FIRST_PAGE, CURSOR_AFTER_SECOND_PAGE),
            history.requestedOffsets()
        )
    }

    @Test
    fun `failure of an earlier request leaves the list waiting for the current one`() = runTest(testDispatcher) {
        startProvider()

        history.cachedFirstPageArrives(rows(1..63), accountChanged = true)
        runCurrent()
        history.cachedFirstPageArrives(rowsWithFees(1..63), accountChanged = false)
        runCurrent()

        history.failRequest(number = 1)
        runCurrent()
        history.answerRequest(number = 2, DataPage(CURSOR_AFTER_SECOND_PAGE, rows(64..76)))
        runCurrent()
        history.answerRequest(number = 3, noMoreData())
        runCurrent()

        assertEquals(ids(1..76), shownIds())
    }

    @Test
    fun `returning to all filters shows the cached page again and goes on loading from it`() = runTest(testDispatcher) {
        startProvider()

        history.cachedFirstPageArrives(rows(1..63), accountChanged = true)
        runCurrent()

        usedFilters.value = setOf(TransactionFilter.TRANSFER)
        runCurrent()
        history.answerRequest(number = 2, DataPage(PageOffset.FullData, rows(1..5)))
        runCurrent()
        assertEquals(ids(1..5), shownIds())

        usedFilters.value = allFilters
        runCurrent()

        assertEquals(ids(1..63), shownIds())

        history.answerRequest(number = 3, DataPage(CURSOR_AFTER_SECOND_PAGE, rows(64..76)))
        runCurrent()
        history.answerRequest(number = 4, noMoreData())
        runCurrent()

        assertEquals(ids(1..76), shownIds())
    }

    private fun TestScope.startProvider() {
        provider = TransactionHistoryProvider(
            walletInteractor = history,
            router = router,
            historyFiltersProviderFactory = historyFiltersProviderFactory,
            resourceManager = resourceManager,
            addressDisplayUseCase = addressDisplayUseCase,
            assetsSourceRegistry = assetSourceRegistry,
            chainRegistry = chainRegistry,
            chainId = CHAIN_ID,
            assetId = ASSET_ID,
            currencyRepository = currencyRepository,
            assetIconProvider = assetIconProvider,
            backgroundDispatcher = testDispatcher
        )
        runCurrent()
    }

    private suspend fun shownIds(): List<String> {
        val listState = provider.state.first().listState as ListState.Data

        return listState.items.filterIsInstance<OperationModel>().map { it.id }
    }

    private fun ids(numbers: IntRange): List<String> = rows(numbers).map { it.id }

    private fun noMoreData() = DataPage<Operation>(PageOffset.FullData, emptyList())

    private fun rows(numbers: IntRange): List<Operation> = numbers.map { number -> row(number, fee = null) }

    // The same rows as the cached page carries them after a later emission, for example once their details are known
    private fun rowsWithFees(numbers: IntRange): List<Operation> = numbers.map { number -> row(number, fee = BigInteger.ONE) }

    private fun row(number: Int, fee: BigInteger?) = Operation(
        id = "operation-$number",
        address = "address",
        type = Operation.Type.Transfer(
            myAddress = "address",
            amount = BigInteger.ONE,
            fiatAmount = null,
            receiver = "address",
            sender = "sender",
            fee = fee
        ),
        time = 0,
        chainAsset = chainAsset,
        extrinsicHash = null,
        status = Operation.Status.COMPLETED
    )

    /**
     * The history as the interactor serves it, under the control of a test: the cached first page arrives when
     * the test says so, and each request for a later page waits until the test answers it.
     */
    private class ControlledHistory(
        delegate: WalletInteractor,
        private val asset: Asset,
    ) : WalletInteractor by delegate {

        private val cachedFirstPage = MutableSharedFlow<OperationsPageChange>(replay = 1)

        private val requests = mutableListOf<PageRequestInFlight>()

        override fun assetFlow(chainId: ChainId, chainAssetId: Int): Flow<Asset> = flowOf(asset)

        override fun operationsFirstPageFlow(chainId: ChainId, chainAssetId: Int): Flow<OperationsPageChange> = cachedFirstPage

        override suspend fun getOperations(
            chainId: ChainId,
            chainAssetId: Int,
            pageSize: Int,
            pageOffset: PageOffset.Loadable,
            filters: Set<TransactionFilter>
        ): Result<DataPage<Operation>> {
            val request = PageRequestInFlight(pageOffset)
            requests += request

            return request.answer.await()
        }

        suspend fun cachedFirstPageArrives(rows: List<Operation>, accountChanged: Boolean) {
            cachedFirstPage.emit(OperationsPageChange(DataPage(CURSOR_AFTER_FIRST_PAGE, rows), accountChanged))
        }

        fun answerRequest(number: Int, page: DataPage<Operation>) {
            requests[number - 1].answer.complete(Result.success(page))
        }

        fun failRequest(number: Int) {
            requests[number - 1].answer.complete(Result.failure(IllegalStateException("request $number failed")))
        }

        fun requestedOffsets(): List<PageOffset.Loadable> = requests.map { it.offset }

        private class PageRequestInFlight(val offset: PageOffset.Loadable) {

            val answer = CompletableDeferred<Result<DataPage<Operation>>>()
        }
    }

    private companion object {

        const val CHAIN_ID = "chain"
        const val ASSET_ID = 0

        val CURSOR_AFTER_FIRST_PAGE = PageOffset.Loadable.Cursor("after the first page")
        val CURSOR_AFTER_SECOND_PAGE = PageOffset.Loadable.Cursor("after the second page")
    }
}
