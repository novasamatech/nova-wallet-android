package io.novafoundation.nova.feature_staking_impl.data.nominationPools.network.blockhain.updater

import io.novafoundation.nova.common.utils.Modules
import io.novafoundation.nova.core.updater.SharedRequestsBuilder
import io.novafoundation.nova.core.updater.SubstrateSubscriptionBuilder
import io.novafoundation.nova.core_db.dao.ExternalBalanceDao
import io.novafoundation.nova.core_db.model.ExternalBalanceLocal
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.domain.updaters.AccountUpdateScope
import io.novafoundation.nova.feature_staking_api.data.nominationPools.pool.PoolAccountDerivation
import io.novafoundation.nova.feature_staking_api.data.nominationPools.pool.PoolAccountDerivation.PoolAccountType
import io.novafoundation.nova.feature_staking_api.domain.nominationPool.model.PoolId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain.Asset.StakingType
import io.novafoundation.nova.runtime.storage.source.StorageDataSource
import io.novafoundation.nova.runtime.storage.source.query.DynamicInstanceBinder
import io.novafoundation.nova.runtime.storage.source.query.StorageQueryContext
import io.novafoundation.nova.test_shared.whenever
import io.novasama.substrate_sdk_android.runtime.RuntimeSnapshot
import io.novasama.substrate_sdk_android.runtime.definitions.types.composite.DictEnum
import io.novasama.substrate_sdk_android.runtime.definitions.types.composite.Struct
import io.novasama.substrate_sdk_android.runtime.definitions.types.primitives.BooleanType
import io.novasama.substrate_sdk_android.runtime.metadata.ExtrinsicMetadata
import io.novasama.substrate_sdk_android.runtime.metadata.RuntimeMetadata
import io.novasama.substrate_sdk_android.runtime.metadata.StorageEntryModifier
import io.novasama.substrate_sdk_android.runtime.metadata.module.Module
import io.novasama.substrate_sdk_android.runtime.metadata.module.Storage
import io.novasama.substrate_sdk_android.runtime.metadata.module.StorageEntry
import io.novasama.substrate_sdk_android.runtime.metadata.module.StorageEntryType
import java.math.BigInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

class PooledBalanceUpdaterTest {

    private val scope = mock(AccountUpdateScope::class.java)

    private val chain = mock(Chain::class.java)

    private val chainAsset = mock(Chain.Asset::class.java)

    private val account = mock(MetaAccount::class.java)

    private val subscription = mock(SharedRequestsBuilder::class.java)

    private val poolAccountDerivation = mock(PoolAccountDerivation::class.java)

    private val daoDelegate = mock(ExternalBalanceDao::class.java)

    private val storedBalances = mutableListOf<ExternalBalanceLocal>()

    private val dao = object : ExternalBalanceDao by daoDelegate {

        override suspend fun insertExternalBalance(externalBalance: ExternalBalanceLocal) {
            removeExternalBalance(
                externalBalance.metaId,
                externalBalance.chainId,
                externalBalance.assetId,
                externalBalance.type,
                externalBalance.subtype
            )
            storedBalances += externalBalance
        }

        override suspend fun removeExternalBalance(metaId: Long, chainId: String, assetId: Int, type: ExternalBalanceLocal.Type, subtype: String?) {
            storedBalances.removeAll {
                it.metaId == metaId && it.chainId == chainId && it.assetId == assetId && it.type == type && it.subtype == subtype
            }
        }
    }

    private val memberAccountId = ByteArray(32) { 1 }

    private val bondedPoolAccountId = ByteArray(32) { 2 }

    @Before
    fun setup() = runBlocking<Unit> {
        whenever(chain.id).thenReturn(CHAIN_ID)
        whenever(chain.assets).thenReturn(listOf(chainAsset))
        whenever(chain.hasSubstrateRuntime).thenReturn(true)
        whenever(chainAsset.id).thenReturn(UTILITY_ASSET_ID)
        whenever(chainAsset.staking).thenReturn(emptyList())
        whenever(account.id).thenReturn(WALLET_ID)
        whenever(account.accountIdIn(chain)).thenReturn(memberAccountId)
        whenever(poolAccountDerivation.derivePoolAccount(PoolId(POOL_ID), PoolAccountType.BONDED, CHAIN_ID)).thenReturn(bondedPoolAccountId)
    }

    @Test
    fun `pool stake is requested by the pallet when the config has no staking types`() = runBlocking<Unit> {
        val storage = remoteStorage(runtimeWith(nominationPools(), staking()), memberOfPool())

        updater(storage).listenForUpdates(subscription, account).collect {}

        assertTrue(POOL_MEMBERS in storage.observedEntries)
        assertEquals(ACTIVE_STAKE + UNBONDING_STAKE, storedPoolStake())
        // The staking types of the config must not take part in the decision at all
        verify(chainAsset, never()).staking
    }

    @Test
    fun `pool stake is the same when the config lists nomination pools`() = runBlocking<Unit> {
        whenever(chainAsset.staking).thenReturn(listOf(StakingType.RELAYCHAIN, StakingType.NOMINATION_POOLS))
        val storage = remoteStorage(runtimeWith(nominationPools(), staking()), memberOfPool())

        updater(storage).listenForUpdates(subscription, account).collect {}

        assertEquals(ACTIVE_STAKE + UNBONDING_STAKE, storedPoolStake())
    }

    @Test
    fun `stake held on the member account is not counted a second time`() = runBlocking<Unit> {
        val heldOnAccount = BigInteger.valueOf(200)
        val storage = remoteStorage(
            runtimeWith(nominationPools(), staking(), delegatedStaking()),
            memberOfPool() + (DELEGATORS to flowOf(struct("amount" to heldOnAccount)))
        )

        updater(storage).listenForUpdates(subscription, account).collect {}

        assertEquals(ACTIVE_STAKE + UNBONDING_STAKE - heldOnAccount, storedPoolStake())
    }

    @Test
    fun `account outside any pool has its stored stake removed`() = runBlocking<Unit> {
        keepPoolStake(BigInteger.TEN)
        val storage = remoteStorage(runtimeWith(nominationPools(), staking()), mapOf(POOL_MEMBERS to flowOf(null)))

        updater(storage).listenForUpdates(subscription, account).collect {}

        assertTrue(POOL_MEMBERS in storage.observedEntries)
        assertEquals(emptyList<ExternalBalanceLocal>(), storedBalances)
    }

    @Test
    fun `runtime without the pallet requests nothing and removes the stored stake whatever the config says`() = runBlocking<Unit> {
        val configs = listOf(emptyList(), listOf(StakingType.NOMINATION_POOLS))

        for (stakingTypes in configs) {
            storedBalances.clear()
            whenever(chainAsset.staking).thenReturn(stakingTypes)
            keepPoolStake(BigInteger.TEN)
            val otherWalletStake = poolStake(metaId = WALLET_ID + 1, amount = BigInteger.ONE)
            val otherBalanceType = poolStake(amount = BigInteger.TWO, type = ExternalBalanceLocal.Type.CROWDLOAN)
            storedBalances += listOf(otherWalletStake, otherBalanceType)
            val storage = remoteStorage(runtimeWith(staking()), decodedValues = emptyMap())

            updater(storage).listenForUpdates(subscription, account).collect {}

            assertEquals(emptyList<String>(), storage.observedEntries)
            assertEquals(0, storage.batchedSubscriptions)
            assertEquals(listOf(otherWalletStake, otherBalanceType), storedBalances)
        }
    }

    @Test
    fun `runtime with pools but without the Staking pallet requests nothing and keeps the stored stake`() = runBlocking<Unit> {
        val keptStake = keepPoolStake(BigInteger.TEN)
        val storage = remoteStorage(runtimeWith(nominationPools()), memberOfPool())

        updater(storage).listenForUpdates(subscription, account).collect {}

        assertEquals(emptyList<String>(), storage.observedEntries)
        assertEquals(0, storage.batchedSubscriptions)
        assertSame(keptStake, storedBalances.single())
    }

    @Test
    fun `chain without a Substrate runtime is never asked for metadata`() = runBlocking<Unit> {
        whenever(chain.hasSubstrateRuntime).thenReturn(false)
        val keptStake = keepPoolStake(BigInteger.TEN)
        val storage = remoteStorage(runtimeWith(nominationPools(), staking()), memberOfPool())

        updater(storage).listenForUpdates(subscription, account).collect {}

        assertEquals(0, storage.subscriptions)
        assertSame(keptStake, storedBalances.single())
    }

    @Test
    fun `wallet without an account on the chain requests nothing`() = runBlocking<Unit> {
        whenever(account.accountIdIn(chain)).thenReturn(null)
        val storage = remoteStorage(runtimeWith(nominationPools(), staking()), memberOfPool())

        updater(storage).listenForUpdates(subscription, account).collect {}

        assertEquals(0, storage.subscriptions)
        assertEquals(emptyList<ExternalBalanceLocal>(), storedBalances)
    }

    @Test
    fun `failed request keeps the stored stake and reports the failure`() = runBlocking<Unit> {
        val keptStake = keepPoolStake(BigInteger.TEN)
        val failure = IllegalStateException("connection lost")
        val failingPoolMembers = flow<Any?> { throw failure }
        val storage = remoteStorage(runtimeWith(nominationPools(), staking()), mapOf(POOL_MEMBERS to failingPoolMembers))

        val result = runCatching { updater(storage).listenForUpdates(subscription, account).collect {} }

        // Coroutines may hand over a copy of the exception with a recovered stack trace
        assertEquals(failure.message, result.exceptionOrNull()?.message)
        assertSame(keptStake, storedBalances.single())
    }

    private fun updater(remoteStorage: StorageDataSource) = PooledBalanceUpdater(
        scope = scope,
        chain = chain,
        remoteStorageSource = remoteStorage,
        poolAccountDerivation = poolAccountDerivation,
        externalBalanceDao = dao
    )

    private fun storedPoolStake(): BigInteger {
        val balance = storedBalances.single()
        assertEquals(WALLET_ID, balance.metaId)
        assertEquals(CHAIN_ID, balance.chainId)
        assertEquals(UTILITY_ASSET_ID, balance.assetId)
        assertEquals(ExternalBalanceLocal.Type.NOMINATION_POOL, balance.type)
        assertEquals(ExternalBalanceLocal.EMPTY_SUBTYPE, balance.subtype)

        return balance.amount
    }

    private fun keepPoolStake(amount: BigInteger): ExternalBalanceLocal {
        return poolStake(amount = amount).also { storedBalances += it }
    }

    private fun poolStake(
        amount: BigInteger,
        metaId: Long = WALLET_ID,
        type: ExternalBalanceLocal.Type = ExternalBalanceLocal.Type.NOMINATION_POOL
    ) = ExternalBalanceLocal(metaId, CHAIN_ID, UTILITY_ASSET_ID, type, ExternalBalanceLocal.EMPTY_SUBTYPE, amount)

    /**
     * A member with 100 of the pool's 1000 points, the pool's bonded account staking 2000,
     * and 10 of the 100 points of an unbonding sub-pool that holds 300.
     */
    private fun memberOfPool(): Map<String, Flow<Any?>> {
        val unbondingEra = BigInteger.valueOf(5)

        val poolMember = struct(
            "poolId" to POOL_ID,
            "points" to BigInteger.valueOf(100),
            "lastRecordedRewardCounter" to BigInteger.ZERO,
            "unbondingEras" to listOf(listOf(unbondingEra, BigInteger.TEN))
        )
        val bondedPool = struct(
            "points" to BigInteger.valueOf(1000),
            "memberCounter" to BigInteger.ONE,
            "commission" to null,
            "state" to DictEnum.Entry("Open", null)
        )
        val unbondingPools = struct(
            "noEra" to struct("points" to BigInteger.ZERO, "balance" to BigInteger.ZERO),
            "withEra" to listOf(listOf(unbondingEra, struct("points" to BigInteger.valueOf(100), "balance" to BigInteger.valueOf(300))))
        )
        val bondedPoolLedger = struct(
            "stash" to bondedPoolAccountId,
            "total" to BigInteger.valueOf(2000),
            "active" to BigInteger.valueOf(2000),
            "unlocking" to emptyList<Any?>(),
            "claimedRewards" to emptyList<Any?>()
        )

        return mapOf(
            POOL_MEMBERS to flowOf(poolMember),
            BONDED_POOLS to flowOf(bondedPool),
            SUB_POOLS to flowOf(unbondingPools),
            STAKING_LEDGER to flowOf(bondedPoolLedger)
        )
    }

    private fun struct(vararg fields: Pair<String, Any?>) = Struct.Instance(mapOf(*fields))

    private fun nominationPools() = module(Modules.NOMINATION_POOLS, "PoolMembers", "BondedPools", "SubPoolsStorage")

    private fun staking() = module(Modules.STAKING, "Ledger")

    private fun delegatedStaking() = module(Modules.DELEGATED_STAKING, "Delegators")

    private fun module(name: String, vararg storageEntries: String): Module {
        val entries = storageEntries.associateWith { entryName ->
            StorageEntry(entryName, StorageEntryModifier.Optional, StorageEntryType.Plain(BooleanType), ByteArray(0), emptyList(), name)
        }

        return Module(name, Storage(name, entries), null, null, emptyMap(), emptyMap(), BigInteger.ZERO)
    }

    private fun runtimeWith(vararg modules: Module): RuntimeSnapshot {
        val metadata = RuntimeMetadata(
            METADATA_VERSION,
            modules.associateBy(Module::name),
            ExtrinsicMetadata(EXTRINSIC_VERSION, emptyList()),
            emptyList()
        )
        val runtime = mock(RuntimeSnapshot::class.java)
        whenever(runtime.metadata).thenReturn(metadata)

        return runtime
    }

    private fun remoteStorage(runtime: RuntimeSnapshot, decodedValues: Map<String, Flow<Any?>>) = FakeRemoteStorage(runtime, decodedValues)

    /**
     * Hands the updater a query context over the given runtime and serves already decoded storage values,
     * so that the real storage bindings of the updater run.
     */
    private class FakeRemoteStorage(
        private val runtime: RuntimeSnapshot,
        private val decodedValues: Map<String, Flow<Any?>>,
    ) : StorageDataSource by mock(StorageDataSource::class.java) {

        val observedEntries = mutableListOf<String>()

        var subscriptions = 0

        var batchedSubscriptions = 0

        override suspend fun <R> subscribe(
            chainId: String,
            subscriptionBuilder: SubstrateSubscriptionBuilder?,
            at: String?,
            applyStorageDefault: Boolean,
            subscribe: suspend StorageQueryContext.() -> Flow<R>
        ): Flow<R> {
            subscriptions++

            return subscribe(queryContext(chainId))
        }

        override suspend fun <R> subscribeBatched(
            chainId: String,
            at: String?,
            subscribe: suspend StorageQueryContext.() -> Flow<R>
        ): Flow<R> {
            batchedSubscriptions++

            return subscribe(queryContext(chainId))
        }

        private fun queryContext(requestedChainId: String): StorageQueryContext {
            return object : StorageQueryContext by mock(StorageQueryContext::class.java) {

                override val chainId = requestedChainId

                override val runtime = this@FakeRemoteStorage.runtime

                override fun <V> StorageEntry.observe(vararg keyArguments: Any?, binding: DynamicInstanceBinder<V>): Flow<V> {
                    val entry = "$moduleName.$name"
                    observedEntries += entry

                    return decodedValues.getValue(entry).map(binding)
                }
            }
        }
    }

    private companion object {

        const val CHAIN_ID = "chain"
        const val WALLET_ID = 7L
        const val UTILITY_ASSET_ID = 0
        const val METADATA_VERSION = 15

        const val POOL_MEMBERS = "NominationPools.PoolMembers"
        const val BONDED_POOLS = "NominationPools.BondedPools"
        const val SUB_POOLS = "NominationPools.SubPoolsStorage"
        const val STAKING_LEDGER = "Staking.Ledger"
        const val DELEGATORS = "DelegatedStaking.Delegators"

        val POOL_ID: BigInteger = BigInteger.ONE
        val EXTRINSIC_VERSION: BigInteger = BigInteger.valueOf(4)

        // 100 of 1000 points of a pool that stakes 2000
        val ACTIVE_STAKE: BigInteger = BigInteger.valueOf(200)

        // 10 of 100 points of an unbonding sub-pool that holds 300
        val UNBONDING_STAKE: BigInteger = BigInteger.valueOf(30)
    }
}
