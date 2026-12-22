package io.novafoundation.nova.feature_wallet_impl.data.network.blockchain.assets.balances.evmNative

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.produceIn
import kotlin.time.Duration.Companion.seconds
import io.novafoundation.nova.core.ethereum.Web3Api
import io.novafoundation.nova.core.updater.SharedRequestsBuilder
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_wallet_api.data.cache.AssetCache
import io.novafoundation.nova.feature_wallet_api.data.cache.updateNonLockableAsset
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.balances.AssetBalance
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.balances.BalanceSyncUpdate
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.balances.model.ChainAssetBalance
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.balances.model.TransferableBalanceUpdatePoint
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.runtime.ethereum.sendSuspend
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.getCallEthereumApiOrThrow
import io.novafoundation.nova.runtime.multiNetwork.getSubscriptionEthereumApiOrThrow
import io.novasama.substrate_sdk_android.runtime.AccountId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import org.web3j.protocol.core.DefaultBlockParameterName
import java.math.BigInteger

private val BALANCE_CHECK_INTERVAL = 6.seconds

private const val MAX_BLOCKS_PER_CHECK = 64

class EvmNativeAssetBalance(
    private val assetCache: AssetCache,
    private val chainRegistry: ChainRegistry,
) : AssetBalance {

    override suspend fun startSyncingBalanceLocks(
        metaAccount: MetaAccount,
        chain: Chain,
        chainAsset: Chain.Asset,
        accountId: AccountId,
        subscriptionBuilder: SharedRequestsBuilder
    ): Flow<*> {
        // Evm native tokens doe not support locks
        return emptyFlow<Nothing>()
    }

    override fun isSelfSufficient(chainAsset: Chain.Asset): Boolean {
        return true
    }

    override suspend fun existentialDeposit(chainAsset: Chain.Asset): BigInteger {
        // Evm native tokens do not have ED
        return BigInteger.ZERO
    }

    override suspend fun queryAccountBalance(chain: Chain, chainAsset: Chain.Asset, accountId: AccountId): ChainAssetBalance {
        val ethereumApi = chainRegistry.getCallEthereumApiOrThrow(chain.id)

        val balance = ethereumApi.getLatestNativeBalance(chain.addressOf(accountId))
        return ChainAssetBalance.fromFree(chainAsset, balance)
    }

    override suspend fun subscribeAccountBalanceUpdatePoint(
        chain: Chain,
        chainAsset: Chain.Asset,
        accountId: AccountId,
    ): Flow<TransferableBalanceUpdatePoint> {
        TODO("Not yet implemented")
    }

    override suspend fun startSyncingBalance(
        chain: Chain,
        chainAsset: Chain.Asset,
        metaAccount: MetaAccount,
        accountId: AccountId,
        subscriptionBuilder: SharedRequestsBuilder
    ): Flow<BalanceSyncUpdate> {
        val subscriptionApi = chainRegistry.getSubscriptionEthereumApiOrThrow(chain.id)
        val callApi = chainRegistry.getCallEthereumApiOrThrow(chain.id)

        val address = chain.addressOf(accountId)

        return flow {
            var currentBalance = callApi.getLatestNativeBalance(address)
            assetCache.updateNonLockableAsset(metaAccount.id, chainAsset, currentBalance)
            emit(BalanceSyncUpdate.NoCause)

            subscriptionApi.newHeadsFlow().map { it.params.result.hash }.balanceCheckBlocks().collect { hashes ->
                val balance = callApi.getLatestNativeBalance(address)
                if (balance != currentBalance) {
                    currentBalance = balance
                    assetCache.updateNonLockableAsset(metaAccount.id, chainAsset, balance)
                    hashes.forEach { emit(BalanceSyncUpdate.CauseFetchable(it)) }
                }
            }
        }
    }

    private suspend fun Web3Api.getLatestNativeBalance(address: String): Balance {
        return ethGetBalance(address, DefaultBlockParameterName.LATEST).sendSuspend().balance
    }
}

internal fun Flow<String>.balanceCheckBlocks(): Flow<Set<String>> = flow {
    coroutineScope {
        val heads = distinctUntilChanged().produceIn(this)
        for (first in heads) {
            val blocks = linkedSetOf(first)
            while (blocks.size < MAX_BLOCKS_PER_CHECK) {
                blocks += heads.tryReceive().getOrNull() ?: break
            }
            emit(blocks)
            delay(BALANCE_CHECK_INTERVAL)
        }
    }
}
