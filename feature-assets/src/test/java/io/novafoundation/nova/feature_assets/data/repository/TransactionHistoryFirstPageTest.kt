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
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.HISTORY_RUNTIME_WAIT_TIMEOUT
import io.novafoundation.nova.feature_wallet_api.data.repository.CoinPriceRepository
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TransactionFilter
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.argThat
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.test_shared.thenSuspendUntilCancelled
import io.novafoundation.nova.test_shared.whenever
import io.novasama.substrate_sdk_android.runtime.AccountId
import io.novasama.substrate_sdk_android.ss58.SS58Encoder.toAddress
import java.math.BigInteger
import kotlin.time.measureTime
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

class TransactionHistoryFirstPageTest {

    private val assetSourceRegistry = mock(AssetSourceRegistry::class.java)

    private val assetSource = mock(AssetSource::class.java)

    private val historySource = mock(AssetHistory::class.java)

    private val operationDao = mock(OperationDao::class.java)

    private val poolAccountDerivation = mock(PoolAccountDerivation::class.java)

    private val mythosMainPotMatcherFactory = mock(MythosMainPotMatcherFactory::class.java)

    private val swapTransferFilterFactory = mock(SwapTransferFilterFactory::class.java)

    private val coinPriceRepository = mock(CoinPriceRepository::class.java)

    private val chain = mock(Chain::class.java)

    private val chainAsset = mock(Chain.Asset::class.java)

    private val currency = mock(Currency::class.java)

    private val repository = RealTransactionHistoryRepository(
        assetSourceRegistry = assetSourceRegistry,
        operationDao = operationDao,
        poolAccountDerivation = poolAccountDerivation,
        mythosMainPotMatcherFactory = mythosMainPotMatcherFactory,
        swapTransferFilterFactory = swapTransferFilterFactory,
        coinPriceRepository = coinPriceRepository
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
        whenever(chain.addressPrefix).thenReturn(ADDRESS_PREFIX.toInt())
        whenever(chainAsset.chainId).thenReturn(CHAIN_ID)
        whenever(chainAsset.id).thenReturn(ASSET_ID)

        whenever(assetSourceRegistry.sourceFor(chainAsset)).thenReturn(assetSource)
        whenever(assetSource.history).thenReturn(historySource)
        whenever(operationDao.observeSwapOperations(userAddress, CHAIN_ID)).thenReturn(flowOf(emptyList()))

        whenever(poolAccountDerivation.poolAccountMatcher(PoolAccountType.REWARD, CHAIN_ID)).thenReturn(poolRewardAccountMatcher)
        // The swap filter belongs to presenting the history: the first page must be stored without applying it
        whenever(swapTransferFilterFactory.create(chain)).thenReturn(hidesEveryOperation)
    }

    @Test
    fun `payout from the pool reward account is not stored next to its reward`() = runBlocking<Unit> {
        firstPageIs(poolReward, poolPayoutTransfer, incomingTransfer)

        syncFirstPage()

        verifyStored("pool-reward", "incoming")
    }

    @Test
    fun `swap commission transfer and the outer batch of a swap are still stored`() = runBlocking<Unit> {
        firstPageIs(swapBatch, commissionTransfer, poolPayoutTransfer)

        syncFirstPage()

        verifyStored("swap-batch", "commission")
    }

    @Test
    fun `network without pool accounts stores the page as it came`() = runBlocking<Unit> {
        whenever(poolAccountDerivation.poolAccountMatcher(PoolAccountType.REWARD, CHAIN_ID)).thenReturn(null)
        firstPageIs(poolPayoutTransfer, incomingTransfer)

        syncFirstPage()

        verifyStored("pool-payout", "incoming")
    }

    /**
     * Waits for the real timeout: the repository switches to its own dispatcher, so test time does not apply.
     */
    @Test
    fun `wait for the system accounts of a runtime that is not ready is bounded and the page is then stored as it came`() = runBlocking<Unit> {
        whenever(poolAccountDerivation.poolAccountMatcher(PoolAccountType.REWARD, CHAIN_ID)).thenSuspendUntilCancelled()
        firstPageIs(poolReward, poolPayoutTransfer)

        syncFirstPage()

        verifyStored("pool-reward", "pool-payout")
    }

    @Test
    fun `page without transfers is stored without waiting for a runtime that never arrives`() = runBlocking<Unit> {
        whenever(poolAccountDerivation.poolAccountMatcher(PoolAccountType.REWARD, CHAIN_ID)).thenSuspendUntilCancelled()
        firstPageIs(poolReward, swapBatch)

        val syncDuration = measureTime { syncFirstPage() }

        // Had the page waited for the system accounts, it would have taken the whole allowed wait
        assertTrue(syncDuration < HISTORY_RUNTIME_WAIT_TIMEOUT)
        verifyStored("pool-reward", "swap-batch")
    }

    @Test
    fun `empty page is stored without waiting for a runtime that never arrives`() = runBlocking<Unit> {
        whenever(poolAccountDerivation.poolAccountMatcher(PoolAccountType.REWARD, CHAIN_ID)).thenSuspendUntilCancelled()
        firstPageIs()

        val syncDuration = measureTime { syncFirstPage() }

        assertTrue(syncDuration < HISTORY_RUNTIME_WAIT_TIMEOUT)
        verifyStored()
    }

    private suspend fun firstPageIs(vararg operations: Operation) {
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
        ).thenReturn(DataPage(PageOffset.FullData, operations.toList()))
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

    private suspend fun verifyStored(vararg operationIds: String) {
        verify(operationDao).insertFromRemote(
            eq(userAddress),
            eq(CHAIN_ID),
            eq(ASSET_ID),
            argThat { stored: List<OperationLocal> -> stored.map { it.base.id } == operationIds.toList() }
        )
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
        const val ASSET_ID = 0
        const val PAGE_SIZE = 10
        const val ADDRESS_PREFIX: Short = 42
    }
}
