package io.novafoundation.nova.feature_gift_impl.domain

import io.novafoundation.nova.runtime.ethereum.EvmRpcException
import java.net.SocketTimeoutException
import io.novafoundation.nova.common.utils.isZero
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransactionService
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.WalletRepository
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.ext.usesOpStackFees
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novasama.substrate_sdk_android.runtime.AccountId
import java.math.BigInteger
import javax.inject.Inject

class IsGiftSpentUseCase @Inject constructor(
    private val evmTransactionService: EvmTransactionService,
    private val walletRepository: WalletRepository,
    private val assetSourceRegistry: AssetSourceRegistry
) {

    @Throws(SocketTimeoutException::class, EvmRpcException::class)
    suspend fun isSpent(chain: Chain, asset: Chain.Asset, sender: AccountId, balance: BigInteger, confirmedSpend: Boolean): Boolean {
        if (balance.isZero) return true
        if (!chain.usesOpStackFees || asset.type != Chain.Asset.Type.EvmNative) return false
        if (!confirmedSpend) {
            val address = chain.addressOf(sender)
            if (walletRepository.pendingEvmSubmission(chain.id, address) != null) return false
            if (walletRepository.confirmedEvmNonce(chain.id, address).isZero) return false
            if (!assetSourceRegistry.sourceFor(asset).history.hasSuccessfulOutgoingTransfer(chain, sender)) return false
        }

        // A confirmed sweep may leave the unused portion of its L1 reserve.
        val fee = evmTransactionService.estimateNativeSweep(chain, sender, balance)
        return balance <= fee.displayAmount
    }
}
