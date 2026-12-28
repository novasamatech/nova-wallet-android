package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainTransferTracking
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novasama.substrate_sdk_android.runtime.AccountId
import java.math.BigInteger

class SwapRecoveryStep(
    val sessionId: String,
    val assetIn: FullChainAssetId,
    val assetOut: FullChainAssetId,
    val execution: SwapStepExecution,
    val amountInPlanks: BigInteger,
    val callExecutionType: CallExecutionType?,
    val executingAccount: AccountId?,
    val crossChainTracking: CrossChainTransferTracking?,
)
