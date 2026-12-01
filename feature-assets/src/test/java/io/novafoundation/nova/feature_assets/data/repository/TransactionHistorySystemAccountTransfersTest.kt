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
import io.novafoundation.nova.test_shared.thenSuspendUntilCancelled
import io.novafoundation.nova.test_shared.thenThrowUnsafe
import io.novafoundation.nova.test_shared.whenever
import io.novasama.substrate_sdk_android.runtime.AccountId
import io.novasama.substrate_sdk_android.ss58.SS58Encoder.toAddress
import io.novasama.substrate_sdk_android.wsrpc.logging.Logger
import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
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

    private val poolRewardAccountMatcher = object : SystemAccountMatcher {

        override fun isSystemAccount(accountId: AccountId) = accountId.contentEquals(poolRewardAccountId)
    }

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
    fun `page without transfers looks no system accounts up`() = runTest(testDispatcher) {
        pageIs(requestedWithPoolRewards = true, poolReward, swapBatch)

        syncFirstPage()

        verifyStored("pool-reward", "swap-batch")
        verifyNoSystemAccountsLookedUp()
    }

    @Test
    fun `empty page looks no system accounts up`() = runTest(testDispatcher) {
        pageIs(requestedWithPoolRewards = true)

        syncFirstPage()

        verifyStored()
        verifyNoSystemAccountsLookedUp()
    }

    @Test
    fun `first page waits for the system accounts for the allowed time only and is then stored as it came`() = runTest(testDispatcher) {
        whenever(poolAccountDerivation.poolAccountMatcher(PoolAccountType.REWARD, CHAIN_ID)).thenSuspendUntilCancelled()
        pageIs(requestedWithPoolRewards = true, poolReward, poolPayoutTransfer)

        syncFirstPage()

        // The lookup never answers, so the page spends the whole allowed wait and nothing beyond it
        assertEquals(HISTORY_RUNTIME_WAIT_TIMEOUT.inWholeMilliseconds, currentTime)
        verifyStored("pool-reward", "pool-payout")
        verify(logger).log(argThat<String> { message -> CHAIN_NAME in message })
    }

    @Test
    fun `failed lookup of system accounts leaves the transfers on the first page instead of failing it`() = runTest(testDispatcher) {
        val failure = IllegalStateException("no runtime calls for the chain")
        whenever(mythosMainPotMatcherFactory.create(chainAsset)).thenThrowUnsafe(failure)
        pageIs(requestedWithPoolRewards = true, poolReward, poolPayoutTransfer)

        syncFirstPage()

        verifyStored("pool-reward", "pool-payout")
        verify(logger).log(argThat<String> { message -> CHAIN_NAME in message })
        verify(logger).log(failure)
    }

    @Test
    fun `failed lookup of system accounts leaves the transfers on a later page instead of failing it`() = runTest(testDispatcher) {
        whenever(mythosMainPotMatcherFactory.create(chainAsset)).thenThrowUnsafe(IllegalStateException("no runtime calls for the chain"))
        pageIs(requestedWithPoolRewards = true, poolReward, poolPayoutTransfer)

        assertEquals(listOf("pool-reward", "pool-payout"), loadLaterPage())
    }

    @Test
    fun `cancellation during the lookup of system accounts is not turned into a stored page`() = runTest(testDispatcher) {
        whenever(mythosMainPotMatcherFactory.create(chainAsset)).thenThrowUnsafe(CancellationException("left the screen"))
        pageIs(requestedWithPoolRewards = true, poolReward, poolPayoutTransfer)

        val result = runCatching { syncFirstPage() }

        assertTrue(result.exceptionOrNull() is CancellationException)
        verify(operationDao, never()).insertFromRemote(any(), any(), eq(ASSET_ID), any())
    }

    private suspend fun pageIs(requestedWithPoolRewards: Boolean, vararg operations: Operation) {
        val page = AssetHistoryPage(DataPage(PageOffset.FullData, operations.toList()), requestedWithPoolRewards)

        whenever(
            historySource.getOperations(
                eq(PAGE_SIZE),
                any(),
                any(),
                any(),
                any(),
                any(),
                any()
            )
        ).thenReturn(page)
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

    private suspend fun verifyPoolAccountsNeverLookedUp() {
        verify(poolAccountDerivation, never()).poolAccountMatcher(any(), any())
    }

    private suspend fun verifyNoSystemAccountsLookedUp() {
        verifyPoolAccountsNeverLookedUp()
        verify(mythosMainPotMatcherFactory, never()).create(any())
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
