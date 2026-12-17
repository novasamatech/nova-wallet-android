package io.novafoundation.nova.feature_swap_impl.domain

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
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.ext.emptyAccountId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import javax.inject.Inject
import kotlinx.coroutines.coroutineScope

internal class SwapDepositFeeEstimator @Inject constructor(
    private val chainRegistry: ChainRegistry,
    private val assetSourceRegistry: AssetSourceRegistry,
    private val accounts: AccountRepository,
) {

    suspend fun estimateFee(pay: Chain.Asset, args: AtomicSwapOperationArgs): AtomicSwapOperationFee = coroutineScope {
        val sender = args.metaAccountId?.let { accounts.getMetaAccount(it) } ?: accounts.getSelectedMetaAccount()
        val chain = chainRegistry.getChain(pay.chainId)
        // The order address is assigned at Confirm. SCALE encodes a placeholder AccountId at the same size.
        val transfer = BaseAssetTransfer(
            sender = sender,
            recipient = chain.addressOf(chain.emptyAccountId()),
            originChain = chain,
            originChainAsset = pay,
            destinationChain = chain,
            destinationChainAsset = pay,
            feePaymentCurrency = args.feePaymentCurrency,
            amount = pay.amountFromPlanks(args.estimatedSwapLimit.estimatedAmountIn),
            transferringMaxAmount = false // The order requires an exact deposit, including when the user selects Max.
        )
        val fee = assetSourceRegistry.sourceFor(pay).transfers.calculateFee(transfer, this)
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
