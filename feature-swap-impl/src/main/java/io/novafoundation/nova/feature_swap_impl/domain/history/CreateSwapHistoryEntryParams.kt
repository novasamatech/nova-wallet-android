package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigDecimal

data class CreateSwapHistoryEntryParams(
    val id: String,
    val metaAccountId: Long,
    val amountIn: BigDecimal,
    val estimatedAmountOut: BigDecimal,
    val requestedAmount: BigDecimal,
    val direction: SwapDirection,
    val slippage: Double,
    val confirmedAt: Long,
    val steps: List<Step>,
    val fees: List<Fee>,
) {

    data class Step(
        val id: String,
        val exchangeType: SwapExchangeType,
        val assetIn: FullChainAssetId,
        val assetOut: FullChainAssetId,
        val poolId: String?,
        val segmentIndex: Int,
        val position: Int,
        val simulation: ChangeNowSimulation = ChangeNowSimulation.DISABLED,
        val estimatedAmountInPlanks: Balance? = null,
        val estimatedAmountOutPlanks: Balance? = null,
    )

    data class Fee(
        val segmentIndex: Int,
        val asset: FullChainAssetId,
        val amountInPlanks: Balance,
        val kind: Kind,
        val submissionOrigin: SubmissionOrigin?,
        val displayAmountInPlanks: Balance = amountInPlanks,
    ) {

        enum class Kind { SUBMISSION, PAID_BY_ACCOUNT, PAID_FROM_AMOUNT, SERVICE_COMMISSION }
    }
}
