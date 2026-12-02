package io.novafoundation.nova.feature_assets.data.repository

import io.novafoundation.nova.common.data.model.DataPage
import io.novafoundation.nova.common.data.model.PageOffset
import io.novafoundation.nova.common.utils.Filter
import io.novafoundation.nova.common.utils.applyFilters
import io.novafoundation.nova.core_db.dao.OperationDao
import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal
import io.novafoundation.nova.core_db.model.operation.OperationJoin
import io.novafoundation.nova.core_db.model.operation.OperationLocal
import io.novafoundation.nova.core_db.model.operation.SwapOperationJoin
import io.novafoundation.nova.core_db.model.operation.SwapTypeJoin
import io.novafoundation.nova.core_db.model.operation.SwapTypeLocal
import io.novafoundation.nova.core_db.model.operation.TransferOperationJoin
import io.novafoundation.nova.feature_account_api.domain.account.system.SystemAccountMatcher
import io.novafoundation.nova.feature_assets.data.mappers.mapOperationLocalToOperation
import io.novafoundation.nova.feature_assets.data.mappers.mapOperationToOperationLocalDb
import io.novafoundation.nova.feature_currency_api.domain.model.Currency
import io.novafoundation.nova.feature_staking_api.data.mythos.MythosMainPotMatcherFactory
import io.novafoundation.nova.feature_staking_api.data.nominationPools.pool.PoolAccountDerivation
import io.novafoundation.nova.feature_staking_api.data.nominationPools.pool.poolRewardAccountMatcher
import io.novafoundation.nova.feature_swap_api.data.history.SwapTransferFilterFactory
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.AssetHistory
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.AssetHistoryPage
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.HISTORY_RUNTIME_WAIT_TIMEOUT
import io.novafoundation.nova.feature_wallet_api.data.repository.CoinPriceRepository
import io.novafoundation.nova.feature_wallet_api.data.repository.getAllCoinPriceHistory
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TransactionFilter
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalCoinRate
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation
import io.novafoundation.nova.feature_wallet_api.domain.model.findNearestCoinRate
import io.novafoundation.nova.runtime.ext.accountIdOrNull
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novasama.substrate_sdk_android.runtime.AccountId
import io.novasama.substrate_sdk_android.wsrpc.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.math.BigInteger
import java.math.MathContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

interface TransactionHistoryRepository {

    suspend fun syncOperationsFirstPage(
        pageSize: Int,
        filters: Set<TransactionFilter>,
        accountId: AccountId,
        chain: Chain,
        chainAsset: Chain.Asset,
        currency: Currency
    )

    suspend fun getOperations(
        pageSize: Int,
        pageOffset: PageOffset.Loadable,
        filters: Set<TransactionFilter>,
        accountId: AccountId,
        chain: Chain,
        chainAsset: Chain.Asset,
        currency: Currency
    ): DataPage<Operation>

    suspend fun operationsFirstPageFlow(
        accountId: AccountId,
        chain: Chain,
        chainAsset: Chain.Asset,
        currency: Currency
    ): Flow<DataPage<Operation>>
}

class RealTransactionHistoryRepository(
    private val assetSourceRegistry: AssetSourceRegistry,
    private val operationDao: OperationDao,
    private val poolAccountDerivation: PoolAccountDerivation,
    private val mythosMainPotMatcherFactory: MythosMainPotMatcherFactory,
    private val swapTransferFilterFactory: SwapTransferFilterFactory,
    private val coinPriceRepository: CoinPriceRepository,
    private val logger: Logger,
    private val backgroundDispatcher: CoroutineDispatcher,
) : TransactionHistoryRepository {

    override suspend fun syncOperationsFirstPage(
        pageSize: Int,
        filters: Set<TransactionFilter>,
        accountId: AccountId,
        chain: Chain,
        chainAsset: Chain.Asset,
        currency: Currency
    ) = withContext(backgroundDispatcher) {
        val historySource = historySourceFor(chainAsset)
        val accountAddress = chain.addressOf(accountId)

        // A cancelled load is not a failed one: it must not reach the cursor write, which marks a token that
        // has no cursor yet as synced with nothing to show
        val firstPageResult = runCatching {
            historySource.loadFirstPage(pageSize, filters, accountId, chain, chainAsset, currency)
        }.onFailure { if (it is CancellationException) throw it }
        // The cached first page is published as soon as the cursor exists, so the cursor is written and the page
        // is stored back to back: anything slow in between would show the history empty meanwhile.
        historySource.additionalFirstPageSync(chain, chainAsset, accountId, firstPageResult.map { it.operations })
        val firstPage = firstPageResult.getOrThrow()

        operationDao.insertFromRemote(accountAddress, chain.id, chainAsset.id, firstPage.storedOperations)
    }

    override suspend fun getOperations(
        pageSize: Int,
        pageOffset: PageOffset.Loadable,
        filters: Set<TransactionFilter>,
        accountId: AccountId,
        chain: Chain,
        chainAsset: Chain.Asset,
        currency: Currency
    ): DataPage<Operation> = withContext(backgroundDispatcher) {
        val historySource = historySourceFor(chainAsset)

        historySource.getFilteredOperations(
            pageSize = pageSize,
            pageOffset = pageOffset,
            filters = filters,
            accountId = accountId,
            chain = chain,
            chainAsset = chainAsset,
            currency = currency
        )
    }

    override suspend fun operationsFirstPageFlow(
        accountId: AccountId,
        chain: Chain,
        chainAsset: Chain.Asset,
        currency: Currency
    ): Flow<DataPage<Operation>> {
        val accountAddress = chain.addressOf(accountId)
        val historySource = historySourceFor(chainAsset)
        // Operations in the database were already accepted by the history source. Applying the
        // remote safety filters again would hide the outer Utility.batchAll of a commissioned swap.
        val localFilters = listOfNotNull(swapTransferFilterFactory.create(chain))
        val operationsFlow = operationDao.observe(accountAddress, chain.id, chainAsset.id)
        val swapOperationsFlow = operationDao.observeSwapOperations(accountAddress, chain.id)
        val transferOperationsFlow = operationDao.observeTransferOperations(accountAddress, chain.id)

        return combine(operationsFlow, swapOperationsFlow, transferOperationsFlow) { operations, swapOperations, transferOperations ->
            val commissionAmounts = transferOperations.commissionAmounts(chain)
            operations to swapOperations.associateByHash(commissionAmounts)
        }
            .transform { (operations, swapOperationsByHash) ->
                emit(mapOperations(operations, chainAsset, chain, emptyList(), swapOperationsByHash).applyFilters(localFilters))

                runCatching { coinPriceRepository.getAllCoinPriceHistory(chainAsset.priceId!!, currency) }
                    .onSuccess {
                        emit(mapOperations(operations, chainAsset, chain, it, swapOperationsByHash).applyFilters(localFilters))
                    }
            }
            .mapLatest { operations ->
                val pageOffset = historySource.getSyncedPageOffset(accountId, chain, chainAsset)

                DataPage(pageOffset, operations)
            }
    }

    private fun mapOperations(
        operations: List<OperationJoin>,
        chainAsset: Chain.Asset,
        chain: Chain,
        coinPrices: List<HistoricalCoinRate>,
        swapOperationsByHash: Map<String, SwapOperationJoin> = emptyMap(),
    ): List<Operation> {
        return operations.mapNotNull { operation ->
            val operationTimestamp = operation.base.time.milliseconds.inWholeSeconds
            val coinPrice = coinPrices.findNearestCoinRate(operationTimestamp)
            val displayOperation = operation.replaceTechnicalSwapBatch(swapOperationsByHash)
            mapOperationLocalToOperation(displayOperation, chainAsset, chain, coinPrice)
        }
    }

    private fun historySourceFor(chainAsset: Chain.Asset): AssetHistory = assetSourceRegistry.sourceFor(chainAsset).history

    private fun List<SwapOperationJoin>.associateByHash(
        commissionAmounts: Map<CommissionTransferKey, BigInteger>,
    ): Map<String, SwapOperationJoin> {
        return mapNotNull { swap ->
            swap.base.hash?.let { hash -> hash to swap.withNetAmountOut(commissionAmounts) }
        }.toMap()
    }

    private fun SwapOperationJoin.withNetAmountOut(
        commissionAmounts: Map<CommissionTransferKey, BigInteger>,
    ): SwapOperationJoin {
        val hash = base.hash ?: return this
        if (base.status != OperationBaseLocal.Status.COMPLETED) return this
        val commission = commissionAmounts[CommissionTransferKey(hash, swap.assetOut.assetId)] ?: return this
        val netAmount = (swap.assetOut.amount - commission).max(BigInteger.ZERO)

        return SwapOperationJoin(
            base = base,
            swap = SwapTypeJoin(
                fee = swap.fee,
                assetIn = swap.assetIn,
                assetOut = SwapTypeLocal.AssetWithAmount(swap.assetOut.assetId, netAmount),
            )
        )
    }

    private fun List<TransferOperationJoin>.commissionAmounts(chain: Chain): Map<CommissionTransferKey, BigInteger> {
        val beneficiaries = swapTransferFilterFactory.commissionBeneficiaryAddresses(chain)
        if (beneficiaries.isEmpty()) return emptyMap()

        return mapNotNull { operation ->
            val hash = operation.base.hash ?: return@mapNotNull null
            val transfer = operation.transfer
            if (operation.base.status != OperationBaseLocal.Status.COMPLETED) return@mapNotNull null
            if (transfer.sender != operation.base.address || transfer.receiver !in beneficiaries) return@mapNotNull null

            CommissionTransferKey(hash, operation.base.assetId) to transfer.amount
        }.groupBy({ it.first }, { it.second })
            .mapValues { (_, amounts) -> amounts.fold(BigInteger.ZERO, BigInteger::add) }
    }

    private fun OperationJoin.replaceTechnicalSwapBatch(swapOperationsByHash: Map<String, SwapOperationJoin>): OperationJoin {
        if (swap == null && !isUtilityBatchAll()) return this

        val knownSwap = base.hash?.let(swapOperationsByHash::get) ?: return this
        if (base.assetId != knownSwap.swap.assetIn.assetId && base.assetId != knownSwap.swap.assetOut.assetId) return this

        return SwapOperationJoin(base, knownSwap.swap).asOperationJoin()
    }

    private fun OperationJoin.isUtilityBatchAll(): Boolean {
        val extrinsic = extrinsic ?: return false

        return extrinsic.module.equals("utility", ignoreCase = true) &&
            (extrinsic.call.equals("batchAll", ignoreCase = true) || extrinsic.call.equals("batch_all", ignoreCase = true))
    }

    private suspend fun AssetHistory.getFilteredOperations(
        pageSize: Int,
        pageOffset: PageOffset.Loadable,
        filters: Set<TransactionFilter>,
        accountId: AccountId,
        chain: Chain,
        chainAsset: Chain.Asset,
        currency: Currency
    ): DataPage<Operation> {
        val historyPage = getOperations(pageSize, pageOffset, filters, accountId, chain, chainAsset, currency)
        val nonFiltered = historyPage.operations

        val pageFilters = createTransactionFilters(historyPage, chain, chainAsset)
        val reconciled = nonFiltered.replaceKnownCommissionOperations(accountId, chain, chainAsset)
        val filtered = reconciled.withNetSwapAmounts(chain).applyFilters(pageFilters)

        return DataPage(nonFiltered.nextOffset, items = filtered)
    }

    private suspend fun List<Operation>.replaceKnownCommissionOperations(
        accountId: AccountId,
        chain: Chain,
        chainAsset: Chain.Asset,
    ): List<Operation> {
        val knownSwaps = operationDao.observeSwapOperations(chain.addressOf(accountId), chain.id).first()
            .associateByHash(emptyMap())
        val commissionBeneficiaries = swapTransferFilterFactory.commissionBeneficiaryAddresses(chain)

        return map { operation ->
            val swap = operation.extrinsicHash?.let(knownSwaps::get) ?: return@map operation
            val assetId = AssetAndChainId(chainAsset.chainId, chainAsset.id)
            if (assetId != swap.swap.assetIn.assetId && assetId != swap.swap.assetOut.assetId) return@map operation
            if (!operation.isTechnicalCommissionOperation(commissionBeneficiaries)) return@map operation

            val mapped = mapOperationLocalToOperation(swap.asOperationJoin(), chainAsset, chain, null) ?: return@map operation
            operation.copy(type = mapped.type)
        }.distinctBy { operation ->
            if (operation.type is Operation.Type.Swap) operation.extrinsicHash ?: operation.id else operation.id
        }
    }

    private fun Operation.isTechnicalCommissionOperation(commissionBeneficiaries: Set<String>): Boolean {
        return when (val operationType = type) {
            is Operation.Type.Extrinsic -> {
                val call = operationType.content as? Operation.Type.Extrinsic.Content.SubstrateCall ?: return false
                call.module.equals("utility", ignoreCase = true) &&
                    (call.call.equals("batchAll", ignoreCase = true) || call.call.equals("batch_all", ignoreCase = true))
            }

            is Operation.Type.Transfer -> {
                operationType.sender == address && operationType.receiver in commissionBeneficiaries
            }

            else -> false
        }
    }

    private fun List<Operation>.withNetSwapAmounts(chain: Chain): List<Operation> {
        val beneficiaries = swapTransferFilterFactory.commissionBeneficiaryAddresses(chain)
        if (beneficiaries.isEmpty()) return this

        val commissions = mapNotNull { operation ->
            val hash = operation.extrinsicHash ?: return@mapNotNull null
            val transfer = operation.type as? Operation.Type.Transfer ?: return@mapNotNull null
            if (operation.status != Operation.Status.COMPLETED) return@mapNotNull null
            if (transfer.sender != operation.address || transfer.receiver !in beneficiaries) return@mapNotNull null

            CommissionTransferKey(hash, AssetAndChainId(operation.chainAsset.chainId, operation.chainAsset.id)) to transfer.amount
        }.groupBy({ it.first }, { it.second })
            .mapValues { (_, amounts) -> amounts.fold(BigInteger.ZERO, BigInteger::add) }

        return map { operation ->
            val hash = operation.extrinsicHash ?: return@map operation
            val swap = operation.type as? Operation.Type.Swap ?: return@map operation
            if (operation.status != Operation.Status.COMPLETED) return@map operation
            val output = swap.amountOut
            val outputId = AssetAndChainId(output.chainAsset.chainId, output.chainAsset.id)
            val commission = commissions[CommissionTransferKey(hash, outputId)] ?: return@map operation
            val netAmount = (output.amount - commission).max(BigInteger.ZERO)
            val netFiatAmount = if (operation.chainAsset.fullId == output.chainAsset.fullId && output.amount > BigInteger.ZERO) {
                swap.fiatAmount?.multiply(netAmount.toBigDecimal())?.divide(output.amount.toBigDecimal(), MathContext.DECIMAL128)
            } else {
                swap.fiatAmount
            }

            operation.copy(type = swap.copy(amountOut = output.copy(amount = netAmount), fiatAmount = netFiatAmount))
        }
    }

    private data class CommissionTransferKey(
        val hash: String,
        val assetId: AssetAndChainId,
    )

    private suspend fun AssetHistory.createTransactionFilters(
        page: AssetHistoryPage,
        chain: Chain,
        chainAsset: Chain.Asset
    ): List<Filter<Operation>> {
        val safetyFilters = listOf(IgnoreUnsafeOperations(this))
        val swapFilters = listOfNotNull(swapTransferFilterFactory.create(chain))
        // A later page waits for its system accounts for as long as their lookup takes
        val systemAccountFilters = systemAccountTransferFilters(
            page,
            chain,
            poolAccountsWaitLimit = null
        ) { lookUpMythosMainPot(chain, chainAsset) }

        return safetyFilters + systemAccountFilters + swapFilters
    }

    /**
     * Everything the first page needs before it is stored. The page comes from the history source alone, while
     * the system accounts are looked up on the chain, so the page waits for each of them for a bounded time only.
     */
    private suspend fun AssetHistory.loadFirstPage(
        pageSize: Int,
        filters: Set<TransactionFilter>,
        accountId: AccountId,
        chain: Chain,
        chainAsset: Chain.Asset,
        currency: Currency
    ): FirstPage = coroutineScope {
        // The Mythos pot does not depend on how the page is requested, so it is looked up alongside the request.
        // The lookup itself has no limit and may take as long as the request does. The allowed wait counts from
        // the same moment and only decides how long the page, once it is here, still waits for the lookup.
        val mythosMainPotLookup = async { lookUpMythosMainPot(chain, chainAsset) }
        val allowedMythosMainPotWait = launch { delay(HISTORY_RUNTIME_WAIT_TIMEOUT) }

        // Persist gross swap amounts and their transfers together. Commission is deducted only
        // when presenting history, otherwise a later database emission can deduct it twice.
        val historyPage = getOperations(pageSize, PageOffset.Loadable.FirstPage, filters, accountId, chain, chainAsset, currency)

        val reconciled = historyPage.operations.replaceKnownCommissionOperations(accountId, chain, chainAsset)
        // Only transfers sent by system accounts are dropped before storing. Swap commission transfers and the
        // outer Utility.batchAll of a commissioned swap still have to be stored: they are reconciled when the
        // history is presented.
        val systemAccountFilters = systemAccountTransferFilters(
            historyPage,
            chain,
            poolAccountsWaitLimit = HISTORY_RUNTIME_WAIT_TIMEOUT
        ) { mythosMainPotLookup.awaitUntilEndOf(allowedMythosMainPotWait, chain) }
        // What is still running was not needed by the page or did not answer in time
        mythosMainPotLookup.cancel()
        allowedMythosMainPotWait.cancel()

        val storedOperations = reconciled
            .applyFilters(systemAccountFilters)
            .map { mapOperationToOperationLocalDb(it, OperationBaseLocal.Source.REMOTE) }

        FirstPage(historyPage.operations, storedOperations)
    }

    private class FirstPage(
        val operations: DataPage<Operation>,
        val storedOperations: List<OperationLocal>
    )

    /**
     * Filters for the transfers of the system accounts hidden from a page: the reward accounts of pools, where
     * their payouts are duplicates, and the Mythos pot. [mythosMainPotMatcher] is asked only when the page has
     * transfers, after the pool accounts.
     */
    private suspend fun systemAccountTransferFilters(
        page: AssetHistoryPage,
        chain: Chain,
        poolAccountsWaitLimit: Duration?,
        mythosMainPotMatcher: suspend () -> SystemAccountMatcher?
    ): List<Filter<Operation>> {
        // Nothing on the page can come from a system account, so it is not held back by their lookup
        if (!page.hasTransfers()) return emptyList()

        val poolPayoutDuplicatesMatcher = lookUpSystemAccount(
            chain,
            waitLimit = poolAccountsWaitLimit
        ) { poolPayoutDuplicatesMatcher(page, chain) }
        val systemAccountMatchers = listOfNotNull(poolPayoutDuplicatesMatcher, mythosMainPotMatcher())

        return systemAccountMatchers.map { IgnoreTransfersFromSystemAccount(it, chain) }
    }

    private suspend fun lookUpMythosMainPot(chain: Chain, chainAsset: Chain.Asset): SystemAccountMatcher? {
        return lookUpSystemAccount(
            chain,
            waitLimit = null
        ) { mythosMainPotMatcherFactory.create(chainAsset) }
    }

    /**
     * Takes the answer of a lookup that was started ahead of its page. An answer that is already there is taken
     * as it is; one that is still on its way is waited for only until [allowedWait] ends.
     */
    private suspend fun Deferred<SystemAccountMatcher?>.awaitUntilEndOf(allowedWait: Job, chain: Chain): SystemAccountMatcher? {
        // select prefers its first clause, so a ready answer wins over a wait that has ended as well
        val answer = select<SystemAccountLookupAnswer?> {
            onAwait { matcher -> SystemAccountLookupAnswer(matcher) }
            allowedWait.onJoin { null }
        }
        if (answer == null) logNotKnownInTime(chain)

        return answer?.matcher
    }

    private fun AssetHistoryPage.hasTransfers(): Boolean = operations.any { it.type is Operation.Type.Transfer }

    /**
     * Hiding the transfers of a system account is optional for a page. When the account cannot be looked up,
     * or does not become known within [waitLimit], its transfers stay in the history instead of the page
     * failing or being held back. Without a limit the lookup is awaited for as long as it takes.
     */
    private suspend fun lookUpSystemAccount(
        chain: Chain,
        waitLimit: Duration?,
        lookUp: suspend () -> SystemAccountMatcher?
    ): SystemAccountMatcher? {
        return try {
            if (waitLimit == null) lookUp() else lookUpWithin(waitLimit, chain, lookUp)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.log("Failed to look up a system account of ${chain.name}, its transfers stay in the history")
            logger.log(e)

            null
        }
    }

    private suspend fun lookUpWithin(
        waitLimit: Duration,
        chain: Chain,
        lookUp: suspend () -> SystemAccountMatcher?
    ): SystemAccountMatcher? {
        // An answer may itself be "no such account", so a missing answer is told apart from it
        val answer = withTimeoutOrNull(waitLimit) { SystemAccountLookupAnswer(lookUp()) }
        if (answer == null) logNotKnownInTime(chain)

        return answer?.matcher
    }

    private fun logNotKnownInTime(chain: Chain) {
        logger.log("A system account of ${chain.name} was not known in time, its transfers stay on the first history page")
    }

    private class SystemAccountLookupAnswer(val matcher: SystemAccountMatcher?)

    /**
     * A pool payout reaches the history twice: as a pool reward and as a transfer from the pool's reward account.
     * The transfer is a duplicate only on a page that was requested with pool rewards. On any other page it is
     * the only trace of the payout, so the pool accounts are not even looked up there. Pool rewards are only
     * requested for the native token, which keeps the lookup away from every other token as well.
     */
    private suspend fun poolPayoutDuplicatesMatcher(page: AssetHistoryPage, chain: Chain): SystemAccountMatcher? {
        if (!page.requestedWithPoolRewards) return null

        return poolAccountDerivation.poolRewardAccountMatcher(chain.id)
    }

    private class IgnoreTransfersFromSystemAccount(
        private val systemAccountMatcher: SystemAccountMatcher,
        private val chain: Chain
    ) : Filter<Operation> {

        override fun shouldInclude(model: Operation): Boolean {
            val operationType = model.type as? Operation.Type.Transfer ?: return true
            val accountId = chain.accountIdOrNull(operationType.sender) ?: return true

            return !systemAccountMatcher.isSystemAccount(accountId)
        }
    }

    private class IgnoreUnsafeOperations(private val assetsHistory: AssetHistory) : Filter<Operation> {

        override fun shouldInclude(model: Operation): Boolean {
            return assetsHistory.isOperationSafe(model)
        }
    }
}
