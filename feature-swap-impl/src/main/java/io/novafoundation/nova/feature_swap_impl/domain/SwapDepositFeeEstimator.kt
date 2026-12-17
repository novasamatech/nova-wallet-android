package io.novafoundation.nova.feature_swap_impl.domain

import java.net.SocketTimeoutException
import io.novafoundation.nova.runtime.ethereum.EvmRpcException
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperationArgs
import io.novafoundation.nova.feature_swap_api.domain.model.SwapMaxAdditionalAmountDeduction
import io.novafoundation.nova.feature_swap_api.domain.model.estimatedAmountIn
import io.novafoundation.nova.feature_swap_api.domain.model.fee.AtomicSwapOperationFee
import io.novafoundation.nova.feature_swap_api.domain.model.fee.SubmissionOnlyAtomicSwapOperationFee
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.existentialDepositInPlanks
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.totalCanBeDroppedBelowMinimumBalance
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.BaseAssetTransfer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.usesEvmTransfers
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.ext.emptyAccountId
import io.novafoundation.nova.runtime.ext.isValidAddress
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import javax.inject.Inject
import kotlinx.coroutines.coroutineScope

internal class SwapDepositFeeEstimator @Inject constructor(
    private val chainRegistry: ChainRegistry,
    private val assetSourceRegistry: AssetSourceRegistry,
    private val accounts: AccountRepository,
) {

    @Throws(SocketTimeoutException::class, EvmRpcException::class)
    suspend fun estimateFee(pay: Chain.Asset, args: AtomicSwapOperationArgs): AtomicSwapOperationFee = coroutineScope {
        val sender = args.metaAccountId?.let { accounts.getMetaAccount(it) } ?: accounts.getSelectedMetaAccount()
        val chain = chainRegistry.getChain(pay.chainId)
        val evm = pay.usesEvmTransfers()
        val depositAddress = args.depositAddress
        if (evm && depositAddress != null) require(chain.isValidAddress(depositAddress))
        val transfer = BaseAssetTransfer(
            sender = sender,
            // emptyAccountId uses non-zero bytes on EVM, so ERC-20 contracts can simulate a transfer before the order exists.
            recipient = depositAddress ?: chain.addressOf(chain.emptyAccountId()),
            originChain = chain,
            originChainAsset = pay,
            destinationChain = chain,
            destinationChainAsset = pay,
            feePaymentCurrency = args.feePaymentCurrency,
            amount = pay.amountFromPlanks(args.estimatedSwapLimit.estimatedAmountIn),
            transferringMaxAmount = false // The order requires an exact deposit, including when the user selects Max.
        )
        val transfers = assetSourceRegistry.sourceFor(pay).transfers
        val fee = if (evm && depositAddress != null) {
            transfers.calculateFeeForSubmission(transfer, this)
        } else {
            transfers.calculateFee(transfer, this)
        }
        if (evm) check(fee is EvmFee)
        SubmissionOnlyAtomicSwapOperationFee(fee)
    }

    suspend fun minimumBalance(pay: Chain.Asset): SwapMaxAdditionalAmountDeduction {
        // SwapInputReserve checks native account consumers using the actual submission origin.
        val minimum = if (pay.type == Chain.Asset.Type.Native || assetSourceRegistry.totalCanBeDroppedBelowMinimumBalance(pay)) {
            Balance.ZERO
        } else {
            assetSourceRegistry.existentialDepositInPlanks(pay)
        }
        return SwapMaxAdditionalAmountDeduction(minimum)
    }
}
