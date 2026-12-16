package io.novafoundation.nova.feature_swap_impl.presentation.common.details

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.ellipsizeMiddle
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA.ExchangerAAssetExchange
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.DepositState
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.Status
import javax.inject.Inject

internal class SwapStagesFormatter @Inject constructor(
    private val resourceManager: ResourceManager,
) {

    fun beforeDeposit(depositStatus: SwapStageStatus = SwapStageStatus.UPCOMING): List<SwapStageModel> = listOf(
        SwapStageModel(title = resourceManager.getString(R.string.swap_external_deposit_stage), status = depositStatus),
        SwapStageModel(title = resourceManager.getString(R.string.swap_external_confirmation_stage), status = SwapStageStatus.UPCOMING),
        SwapStageModel(title = resourceManager.getString(R.string.swap_external_payout_stage), status = SwapStageStatus.UPCOMING),
    )

    fun format(order: ExternalSwapExecution, refund: String? = null): List<SwapStageModel> {
        val (deposit, confirmation, payout) = beforeDeposit()
        val deposited = deposit.copy(status = SwapStageStatus.COMPLETED)
        val confirmed = confirmation.copy(status = SwapStageStatus.COMPLETED)

        return when (order.progressStatus) {
            Status.AWAITING_DEPOSIT -> listOf(deposit.copy(status = SwapStageStatus.ACTIVE), confirmation, payout)
            Status.CONFIRMING -> listOf(deposited, confirmation.copy(status = SwapStageStatus.ACTIVE), payout)
            Status.EXCHANGING -> listOf(deposited, confirmed, payout.copy(status = SwapStageStatus.ACTIVE))
            Status.COMPLETED -> listOf(deposited, confirmed, payout.copy(status = SwapStageStatus.COMPLETED))
            Status.ON_HOLD -> listOf(deposited, confirmed, onHold())
            Status.REFUNDED -> listOf(deposited, confirmed, refunded(order, refund))
            Status.FAILED -> {
                // An order can fail before ChangeNOW reports a deposit.
                val payment = if (order.hasProviderDeposit) deposited else deposit.copy(status = SwapStageStatus.UNKNOWN)
                listOf(payment, confirmation.copy(status = SwapStageStatus.UNKNOWN), failed(order))
            }
            Status.EXPIRED -> {
                val reason = if (order.hasProviderDeposit || order.signedHash != null) null else resourceManager.getString(R.string.swap_stage_expired)
                val expired = SwapStageModel(title = resourceManager.getString(R.string.common_expired), status = SwapStageStatus.FAILED, subtitle = reason)
                if (order.hasProviderDeposit) listOf(deposited, expired, payout) else listOf(expired, confirmation, payout)
            }
            Status.DEPOSIT_FAILED, Status.DEPOSIT_BLOCKED -> {
                val title = if (order.status == Status.DEPOSIT_FAILED) R.string.common_failed else R.string.swap_history_deposit_blocked
                val failure = SwapStageModel(title = resourceManager.getString(title), status = SwapStageStatus.FAILED)
                listOf(failure, confirmation, payout)
            }
            Status.UNKNOWN -> if (order.hasProviderDeposit) {
                listOf(deposited, confirmation.copy(status = SwapStageStatus.UNKNOWN), payout)
            } else {
                listOf(deposit.copy(status = SwapStageStatus.UNKNOWN), confirmation, payout)
            }
        }
    }

    fun depositMessage(order: ExternalSwapExecution, pay: String): String = when (order.depositState) {
        DepositState.Simulated -> resourceManager.getString(R.string.swap_simulation_waiting)
        DepositState.ReadyToSubmit -> resourceManager.getString(R.string.swap_order_deposit_pending)
        DepositState.Signing -> resourceManager.getString(R.string.swap_order_deposit_signing)
        DepositState.Submitting -> resourceManager.getString(R.string.swap_execution_progress_transfer_label, pay, ExchangerAAssetExchange.DISPLAY_NAME)
        DepositState.Submitted, DepositState.ProviderConfirmed -> resourceManager.getString(R.string.swap_order_deposit_submitted)
        DepositState.SubmissionUnknown -> resourceManager.getString(R.string.swap_order_deposit_unknown)
        DepositState.Rejected -> resourceManager.getString(R.string.swap_order_deposit_rejected)
        DepositState.Closed -> resourceManager.getString(R.string.swap_execution_progress_transfer_label, pay, ExchangerAAssetExchange.DISPLAY_NAME)
    }

    private fun onHold() = SwapStageModel(
        title = resourceManager.getString(R.string.swap_history_on_hold),
        status = SwapStageStatus.ON_HOLD,
        subtitle = resourceManager.getString(R.string.swap_stage_verifying),
    )

    private fun failed(order: ExternalSwapExecution) = SwapStageModel(
        title = resourceManager.getString(R.string.common_failed),
        status = SwapStageStatus.FAILED,
        subtitle = resourceManager.getString(R.string.swap_stage_exchange_id, order.orderId),
    )

    private fun refunded(order: ExternalSwapExecution, refund: String?) = SwapStageModel(
        title = resourceManager.getString(R.string.swap_external_refunded),
        status = SwapStageStatus.REFUNDED,
        subtitle = refund?.let { resourceManager.getString(R.string.swap_operations_summary, it, order.refundAddress.ellipsizeMiddle(4)) },
    )
}
