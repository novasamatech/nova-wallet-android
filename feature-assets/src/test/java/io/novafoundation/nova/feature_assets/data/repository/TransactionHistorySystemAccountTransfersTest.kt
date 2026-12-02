package io.novafoundation.nova.feature_assets.data.repository

import io.novafoundation.nova.common.data.model.DataPage
import io.novafoundation.nova.common.data.model.PageOffset
import io.novafoundation.nova.common.utils.Filter
import io.novafoundation.nova.core_db.dao.OperationDao
import io.novafoundation.nova.core_db.model.operation.OperationLocal
import io.novafoundation.nova.feature_account_api.domain.account.system.SystemAccountMatcher
import io.novafoundation.nova.feature_currency_api.domain.model.Currency
import io.novafoundation.nova.feature_staking_api.data.mythos.MythosMainPotMatcherFactory
import io.novafoundation.nova.feature_staking_api.data.nominationPools.pool.PoolAccountDerivation
import io.novafoundation.nova.feature_staking_api.data.nominationPools.pool.PoolAccountDerivation.PoolAccountType
import io.novafoundation.nova.feature_swap_api.data.history.SwapTransferFilterFactory
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSource
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.AssetHistory
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.AssetHistoryPage
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.HISTORY_RUNTIME_WAIT_TIMEOUT
import io.novafoundation.nova.feature_wallet_api.data.repository.CoinPriceRepository
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TransactionFilter
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.argThat
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.test_shared.thenSuspend
import io.novafoundation.nova.test_shared.thenSuspendUntilCancelled
import io.novafoundation.nova.test_shared.thenThrowUnsafe
import io.novafoundation.nova.test_shared.whenever
import io.novasama.substrate_sdk_android.runtime.AccountId
import io.novasama.substrate_sdk_android.ss58.SS58Encoder.toAddress
import io.novasama.substrate_sdk_android.wsrpc.logging.Logger
import java.io.IOException
import java.math.BigInteger
import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

class TransactionHistorySystemAccountTransfersTest {

    private val assetSourceRegistry = mock(AssetSourceRegistry::class.java)

    private val assetSource = mock(AssetSource::class.java)

    private val historySource = mock(AssetHistory::class.java)

    private val operationDao = mock(OperationDao::class.java)

    private val poolAccountDerivation = mock(PoolAccountDerivation::class.java)

    private val mythosMainPotMatcherFactory = mock(MythosMainPotMatcherFactory::class.java)

    private val swapTransferFilterFactory = mock(SwapTransferFilterFactory::class.java)

    private val coinPriceRepository = mock(CoinPriceRepository::class.java)

    private val logger = mock(Logger::class.java)

    // The repository works on this dispatcher, so its waits run on the test's virtual time
    private val testDispatcher = StandardTestDispatcher()

    private val chain = mock(Chain::class.java)

    private val chainAsset = mock(Chain.Asset::class.java)

    private val currency = mock(Currency::class.java)

    private val repository = RealTransactionHistoryRepository(
        assetSourceRegistry = assetSourceRegistry,
        operationDao = operationDao,
        poolAccountDerivation = poolAccountDerivation,
        mythosMainPotMatcherFactory = mythosMainPotMatcherFactory,
        swapTransferFilterFactory = swapTransferFilterFactory,
        coinPriceRepository = coinPriceRepository,
        logger = logger,
        backgroundDispatcher = testDispatcher
    )

    private val userAccountId = ByteArray(32) { 1 }

    private val poolRewardAccountId = ByteArray(32) { 2 }

    private val userAddress = userAccountId.toAddress(ADDRESS_PREFIX)

    private val poolRewardAddress = poolRewardAccountId.toAddress(ADDRESS_PREFIX)

    private val commissionAddress = ByteArray(32) { 3 }.toAddress(ADDRESS_PREFIX)

    private val mythosMainPotAccountId = ByteArray(32) { 4 }

    private val mythosMainPotAddress = mythosMainPotAccountId.toAddress(ADDRESS_PREFIX)

    private val poolRewardAccountMatcher = object : SystemAccountMatcher {

        override fun isSystemAccount(accountId: AccountId) = accountId.contentEquals(poolRewardAccountId)
    }

    private val mythosMainPotMatcher = object : SystemAccountMatcher {

        override fun isSystemAccount(accountId: AccountId) = accountId.contentEquals(mythosMainPotAccountId)
    }

    private val requestShorterThanAllowedWait = HISTORY_RUNTIME_WAIT_TIMEOUT / 2

    private val requestLongerThanAllowedWait = HISTORY_RUNTIME_WAIT_TIMEOUT * 2

    private val hidesEveryOperation = object : Filter<Operation> {

        override fun shouldInclude(model: Operation) = false
    }

    private val poolReward = operation(
        id = "pool-reward",
        type = Operation.Type.Reward(
            amount = BigInteger.TEN,
            fiatAmount = null,
            isReward = true,
            eventId = "1-1",
            kind = Operation.Type.Reward.RewardKind.Pool(poolId = 1)
        )
    )

    private val poolPayoutTransfer = operation(id = "pool-payout", type = transfer(sender = poolRewardAddress, receiver = userAddress))

    private val mythosPotTransfer = operation(id = "mythos-pot", type = transfer(sender = mythosMainPotAddress, receiver = userAddress))

    private val incomingTransfer = operation(id = "incoming", type = transfer(sender = commissionAddress, receiver = userAddress))

    private val commissionTransfer = operation(id = "commission", type = transfer(sender = userAddress, receiver = commissionAddress))

    private val swapBatch = operation(
        id = "swap-batch",
        type = Operation.Type.Extrinsic(
            content = Operation.Type.Extrinsic.Content.SubstrateCall(module = "utility", call = "batchAll"),
            fee = BigInteger.ONE,
            fiatFee = null
        )
    )

    @Before
    fun setup() = runBlocking<Unit> {
        whenever(chain.id).thenReturn(CHAIN_ID)
        whenever(chain.name).thenReturn(CHAIN_NAME)
        whenever(chain.addressPrefix).thenReturn(ADDRESS_PREFIX.toInt())
        whenever(chainAsset.chainId).thenReturn(CHAIN_ID)
        whenever(chainAsset.id).thenReturn(ASSET_ID)

        whenever(assetSourceRegistry.sourceFor(chainAsset)).thenReturn(assetSource)
        whenever(assetSource.history).thenReturn(historySource)
        whenever(historySource.isOperationSafe(any())).thenReturn(true)
        whenever(operationDao.observeSwapOperations(userAddress, CHAIN_ID)).thenReturn(flowOf(emptyList()))

        whenever(poolAccountDerivation.poolAccountMatcher(PoolAccountType.REWARD, CHAIN_ID)).thenReturn(poolRewardAccountMatcher)
    }

    @Test
    fun `first page requested with pool rewards does not store the payout transfer next to its reward`() = runTest(testDispatcher) {
        pageIs(requestedWithPoolRewards = true, poolReward, poolPayoutTransfer, incomingTransfer)

        syncFirstPage()

        verifyStored("pool-reward", "incoming")
    }

    @Test
    fun `later page requested with pool rewards hides the payout transfer`() = runTest(testDispatcher) {
        pageIs(requestedWithPoolRewards = true, poolReward, poolPayoutTransfer, incomingTransfer)

        assertEquals(listOf("pool-reward", "incoming"), loadLaterPage())
    }

    @Test
    fun `first page requested without pool rewards keeps the payout transfer and never looks the pool accounts up`() = runTest(testDispatcher) {
        pageIs(requestedWithPoolRewards = false, poolPayoutTransfer, incomingTransfer)

        syncFirstPage()

        verifyStored("pool-payout", "incoming")
        verifyPoolAccountsNeverLookedUp()
    }

    @Test
    fun `later page requested without pool rewards keeps the payout transfer and never looks the pool accounts up`() = runTest(testDispatcher) {
        pageIs(requestedWithPoolRewards = false, poolPayoutTransfer, incomingTransfer)

        assertEquals(listOf("pool-payout", "incoming"), loadLaterPage())
        verifyPoolAccountsNeverLookedUp()
    }

    @Test
    fun `swap commission transfer and the outer batch of a swap are still stored on the first page`() = runTest(testDispatcher) {
        // The swap filter belongs to presenting the history: the first page must be stored without applying it
        whenever(swapTransferFilterFactory.create(chain)).thenReturn(hidesEveryOperation)
        pageIs(requestedWithPoolRewards = true, swapBatch, commissionTransfer, poolPayoutTransfer)

        syncFirstPage()

        verifyStored("swap-batch", "commission")
    }

    @Test
    fun `later page still applies the swap filter`() = runTest(testDispatcher) {
        whenever(swapTransferFilterFactory.create(chain)).thenReturn(hidesEveryOperation)
        pageIs(requestedWithPoolRewards = true, poolReward, incomingTransfer)

        assertEquals(emptyList<String>(), loadLaterPage())
    }

    @Test
    fun `network without pool accounts stores the page as it came`() = runTest(testDispatcher) {
        whenever(poolAccountDerivation.poolAccountMatcher(PoolAccountType.REWARD, CHAIN_ID)).thenReturn(null)
        pageIs(requestedWithPoolRewards = true, poolPayoutTransfer, incomingTransfer)

        syncFirstPage()

        verifyStored("pool-payout", "incoming")
    }

    @Test
    fun `page without transfers is stored without waiting for system accounts that never answer`() = runTest(testDispatcher) {
        whenever(mythosMainPotMatcherFactory.create(chainAsset)).thenSuspendUntilCancelled()
        pageArrivesAfter(requestShorterThanAllowedWait, requestedWithPoolRewards = true, poolReward, swapBatch)

        syncFirstPage()

        // The lookup was already running when the page arrived, and the page did not stay for the rest of its wait
        verify(mythosMainPotMatcherFactory).create(chainAsset)
        assertEquals(requestShorterThanAllowedWait.inWholeMilliseconds, currentTime)
        verifyStored("pool-reward", "swap-batch")
        verifyPoolAccountsNeverLookedUp()
    }

    @Test
    fun `empty page is stored without waiting for system accounts that never answer`() = runTest(testDispatcher) {
        whenever(mythosMainPotMatcherFactory.create(chainAsset)).thenSuspendUntilCancelled()
        pageArrivesAfter(requestShorterThanAllowedWait, requestedWithPoolRewards = true)

        syncFirstPage()

        verify(mythosMainPotMatcherFactory).create(chainAsset)
        assertEquals(requestShorterThanAllowedWait.inWholeMilliseconds, currentTime)
        verifyStored()
        verifyPoolAccountsNeverLookedUp()
    }

    @Test
    fun `first page waits for the pool accounts for the allowed time only and is then stored as it came`() = runTest(testDispatcher) {
        whenever(poolAccountDerivation.poolAccountMatcher(PoolAccountType.REWARD, CHAIN_ID)).thenSuspendUntilCancelled()
        pageIs(requestedWithPoolRewards = true, poolReward, poolPayoutTransfer)

        syncFirstPage()

        // The lookup never answers, so the page spends the whole allowed wait and nothing beyond it
        assertEquals(HISTORY_RUNTIME_WAIT_TIMEOUT.inWholeMilliseconds, currentTime)
        verifyStored("pool-reward", "pool-payout")
        verify(logger).log(argThat<String> { message -> CHAIN_NAME in message })
    }

    @Test
    fun `lookups that never answer are waited for together, not one after another`() = runTest(testDispatcher) {
        whenever(poolAccountDerivation.poolAccountMatcher(PoolAccountType.REWARD, CHAIN_ID)).thenSuspendUntilCancelled()
        whenever(mythosMainPotMatcherFactory.create(chainAsset)).thenSuspendUntilCancelled()
        pageIs(requestedWithPoolRewards = true, poolReward, poolPayoutTransfer)

        syncFirstPage()

        assertEquals(HISTORY_RUNTIME_WAIT_TIMEOUT.inWholeMilliseconds, currentTime)
        verifyStored("pool-reward", "pool-payout")
    }

    @Test
    fun `Mythos pot is looked up alongside the request, so its wait does not follow the request`() = runTest(testDispatcher) {
        pageArrivesAfter(requestShorterThanAllowedWait, requestedWithPoolRewards = false, incomingTransfer)
        whenever(mythosMainPotMatcherFactory.create(chainAsset)).thenSuspendUntilCancelled()

        syncFirstPage()

        // In series the page would take the request and then the whole allowed wait
        assertEquals(HISTORY_RUNTIME_WAIT_TIMEOUT.inWholeMilliseconds, currentTime)
        verifyStored("incoming")
    }

    @Test
    fun `Mythos pot found after the allowed wait but before the page arrived still hides its transfers`() = runTest(testDispatcher) {
        // On a cold start the request waits for the runtime as well, so the page comes after the allowed wait
        val lookupDuration = HISTORY_RUNTIME_WAIT_TIMEOUT + requestShorterThanAllowedWait
        pageArrivesAfter(requestLongerThanAllowedWait, requestedWithPoolRewards = false, mythosPotTransfer, incomingTransfer)
        whenever(mythosMainPotMatcherFactory.create(chainAsset)).thenSuspend {
            delay(lookupDuration)
            mythosMainPotMatcher
        }

        syncFirstPage()

        assertEquals(requestLongerThanAllowedWait.inWholeMilliseconds, currentTime)
        verifyStored("incoming")
    }

    @Test
    fun `Mythos pot not found during a request longer than the allowed wait is not waited for any longer`() = runTest(testDispatcher) {
        pageArrivesAfter(requestLongerThanAllowedWait, requestedWithPoolRewards = false, mythosPotTransfer, incomingTransfer)
        whenever(mythosMainPotMatcherFactory.create(chainAsset)).thenSuspendUntilCancelled()

        syncFirstPage()

        assertEquals(requestLongerThanAllowedWait.inWholeMilliseconds, currentTime)
        verifyStored("mythos-pot", "incoming")
    }

    @Test
    fun `cursor is written and the page is stored back to back, after the lookups`() = runTest(testDispatcher) {
        var cursorWrittenAt: Long? = null
        var pageStoredAt: Long? = null
        whenever(historySource.additionalFirstPageSync(any(), any(), any(), anyPageResult())).thenSuspend { cursorWrittenAt = currentTime }
        whenever(operationDao.insertFromRemote(any(), any(), eq(ASSET_ID), any())).thenSuspend { pageStoredAt = currentTime }
        whenever(poolAccountDerivation.poolAccountMatcher(PoolAccountType.REWARD, CHAIN_ID)).thenSuspendUntilCancelled()
        pageIs(requestedWithPoolRewards = true, poolReward, poolPayoutTransfer)

        syncFirstPage()

        // Nothing waits between the two: the cached page is published once the cursor exists
        assertEquals(HISTORY_RUNTIME_WAIT_TIMEOUT.inWholeMilliseconds, cursorWrittenAt)
        assertEquals(cursorWrittenAt, pageStoredAt)

        val poolLookupOrder = inOrder(poolAccountDerivation, historySource, operationDao)
        poolLookupOrder.verify(poolAccountDerivation).poolAccountMatcher(PoolAccountType.REWARD, CHAIN_ID)
        poolLookupOrder.verify(historySource).additionalFirstPageSync(any(), any(), any(), anyPageResult())
        poolLookupOrder.verify(operationDao).insertFromRemote(any(), any(), eq(ASSET_ID), any())
        poolLookupOrder.verifyNoMoreInteractions()

        // The two lookups run side by side, so each is only required to come before the cursor write
        val mythosLookupOrder = inOrder(mythosMainPotMatcherFactory, historySource)
        mythosLookupOrder.verify(mythosMainPotMatcherFactory).create(chainAsset)
        mythosLookupOrder.verify(historySource).additionalFirstPageSync(any(), any(), any(), anyPageResult())
    }

    @Test
    fun `failed lookup of the pool accounts leaves the transfers on the first page instead of failing it`() = runTest(testDispatcher) {
        val failure = IllegalStateException("no runtime for the chain")
        whenever(poolAccountDerivation.poolAccountMatcher(PoolAccountType.REWARD, CHAIN_ID)).thenThrowUnsafe(failure)
        pageIs(requestedWithPoolRewards = true, poolReward, poolPayoutTransfer)

        syncFirstPage()

        verifyStored("pool-reward", "pool-payout")
        verify(logger).log(argThat<String> { message -> CHAIN_NAME in message })
        verifyLogged(failure)
    }

    @Test
    fun `failed lookup of the Mythos pot neither fails the first page nor stops the pool payout from being hidden`() = runTest(testDispatcher) {
        val failure = IllegalStateException("no runtime calls for the chain")
        whenever(mythosMainPotMatcherFactory.create(chainAsset)).thenThrowUnsafe(failure)
        pageIs(requestedWithPoolRewards = true, poolReward, poolPayoutTransfer)

        syncFirstPage()

        verifyStored("pool-reward")
        verifyLogged(failure)
    }

    @Test
    fun `failed lookup of the pool accounts leaves the transfers on a later page instead of failing it`() = runTest(testDispatcher) {
        whenever(poolAccountDerivation.poolAccountMatcher(PoolAccountType.REWARD, CHAIN_ID))
            .thenThrowUnsafe(IllegalStateException("no runtime for the chain"))
        pageIs(requestedWithPoolRewards = true, poolReward, poolPayoutTransfer)

        assertEquals(listOf("pool-reward", "pool-payout"), loadLaterPage())
    }

    @Test
    fun `failed lookup of the Mythos pot neither fails a later page nor stops the pool payout from being hidden`() = runTest(testDispatcher) {
        val failure = IllegalStateException("no runtime calls for the chain")
        whenever(mythosMainPotMatcherFactory.create(chainAsset)).thenThrowUnsafe(failure)
        pageIs(requestedWithPoolRewards = true, poolReward, poolPayoutTransfer)

        assertEquals(listOf("pool-reward"), loadLaterPage())
        verifyLogged(failure)
    }

    @Test
    fun `failed first page request fails the sync without waiting for the Mythos pot and stores nothing`() = runTest(testDispatcher) {
        val failure = IOException("history source is unreachable")
        whenever(firstPageRequest()).thenSuspend {
            delay(requestShorterThanAllowedWait)
            throw failure
        }
        whenever(mythosMainPotMatcherFactory.create(chainAsset)).thenSuspendUntilCancelled()

        val result = runCatching { syncFirstPage() }

        // The lookup that never answers ends with the request instead of keeping the failure back
        assertEquals(requestShorterThanAllowedWait.inWholeMilliseconds, currentTime)
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(failure.message, result.exceptionOrNull()?.message)
        verify(historySource).additionalFirstPageSync(any(), any(), any(), failedPageResult())
        verify(operationDao, never()).insertFromRemote(any(), any(), eq(ASSET_ID), any())
    }

    @Test
    fun `cancellation during the lookup of system accounts is not turned into a stored page`() = runTest(testDispatcher) {
        whenever(poolAccountDerivation.poolAccountMatcher(PoolAccountType.REWARD, CHAIN_ID))
            .thenThrowUnsafe(CancellationException("left the screen"))
        pageIs(requestedWithPoolRewards = true, poolReward, poolPayoutTransfer)

        val result = runCatching { syncFirstPage() }

        assertTrue(result.exceptionOrNull() is CancellationException)
        verifyNeitherCursorWrittenNorPageStored()
    }

    @Test
    fun `sync cancelled during the first page request writes no cursor and stores no page`() = runTest(testDispatcher) {
        whenever(firstPageRequest()).thenSuspendUntilCancelled()

        val sync = launch { syncFirstPage() }
        runCurrent()
        verify(historySource).getOperations(eq(PAGE_SIZE), any(), any(), any(), any(), any(), any())
        sync.cancelAndJoin()

        verifyNeitherCursorWrittenNorPageStored()
    }

    private suspend fun pageIs(requestedWithPoolRewards: Boolean, vararg operations: Operation) {
        whenever(firstPageRequest()).thenReturn(page(requestedWithPoolRewards, *operations))
    }

    private suspend fun pageArrivesAfter(requestDuration: Duration, requestedWithPoolRewards: Boolean, vararg operations: Operation) {
        val page = page(requestedWithPoolRewards, *operations)
        whenever(firstPageRequest()).thenSuspend {
            delay(requestDuration)
            page
        }
    }

    private fun page(requestedWithPoolRewards: Boolean, vararg operations: Operation): AssetHistoryPage {
        return AssetHistoryPage(DataPage(PageOffset.FullData, operations.toList()), requestedWithPoolRewards)
    }

    private suspend fun firstPageRequest(): AssetHistoryPage {
        return historySource.getOperations(
            eq(PAGE_SIZE),
            any(),
            any(),
            any(),
            any(),
            any(),
            any()
        )
    }

    private suspend fun syncFirstPage() {
        repository.syncOperationsFirstPage(
            pageSize = PAGE_SIZE,
            filters = TransactionFilter.values().toSet(),
            accountId = userAccountId,
            chain = chain,
            chainAsset = chainAsset,
            currency = currency
        )
    }

    private suspend fun loadLaterPage(): List<String> {
        val page = repository.getOperations(
            pageSize = PAGE_SIZE,
            pageOffset = PageOffset.Loadable.Cursor("second page"),
            filters = TransactionFilter.values().toSet(),
            accountId = userAccountId,
            chain = chain,
            chainAsset = chainAsset,
            currency = currency
        )

        return page.map { it.id }
    }

    private suspend fun verifyStored(vararg operationIds: String) {
        verify(operationDao).insertFromRemote(
            eq(userAddress),
            eq(CHAIN_ID),
            eq(ASSET_ID),
            argThat { stored: List<OperationLocal> -> stored.map { it.base.id } == operationIds.toList() }
        )
    }

    // The exception may reach the log as a copy with a recovered stack trace, so it is recognized by its message
    private fun verifyLogged(failure: Exception) {
        verify(logger).log(argThat<Throwable> { logged -> logged.message == failure.message })
    }

    /**
     * Matches any result of the first page. A `Result` argument is an inline class, so the matcher
     * has to hand back a real instance instead of the `null` that `any()` returns.
     */
    private fun anyPageResult(): Result<DataPage<Operation>> {
        any<Any?>()

        return Result.success(DataPage.empty())
    }

    /**
     * Matches a failed result of the first page. The mock receives a `Result` unwrapped: the page itself when
     * it succeeded, otherwise Kotlin's internal holder of the failure, which is recognized by not being a page.
     */
    private fun failedPageResult(): Result<DataPage<Operation>> {
        argThat<Any?> { passedResult -> passedResult !is DataPage<*> }

        return Result.success(DataPage.empty())
    }

    private suspend fun verifyNeitherCursorWrittenNorPageStored() {
        verify(historySource, never()).additionalFirstPageSync(any(), any(), any(), anyPageResult())
        verify(operationDao, never()).insertFromRemote(any(), any(), eq(ASSET_ID), any())
    }

    private suspend fun verifyPoolAccountsNeverLookedUp() {
        verify(poolAccountDerivation, never()).poolAccountMatcher(any(), any())
    }

    private fun operation(id: String, type: Operation.Type) = Operation(
        id = id,
        address = userAddress,
        type = type,
        time = 0,
        chainAsset = chainAsset,
        extrinsicHash = null,
        status = Operation.Status.COMPLETED
    )

    private fun transfer(sender: String, receiver: String) = Operation.Type.Transfer(
        myAddress = userAddress,
        amount = BigInteger.TEN,
        fiatAmount = null,
        receiver = receiver,
        sender = sender,
        fee = null
    )

    private companion object {

        const val CHAIN_ID = "chain"
        const val CHAIN_NAME = "Test network"
        const val ASSET_ID = 0
        const val PAGE_SIZE = 10
        const val ADDRESS_PREFIX: Short = 42
    }
}
