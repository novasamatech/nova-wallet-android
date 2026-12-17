package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.feature_swap_impl.data.exchanger.DepositTransferStatusSource
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderRepository
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.Status
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation
import java.io.IOException
import javax.inject.Inject

class ExternalSwapDepositReconciler @Inject constructor(
    private val orderRepository: ExchangerAOrderRepository,
    private val depositTransferStatusSource: DepositTransferStatusSource,
) {

    @Throws(IOException::class)
    suspend fun reconcile(key: OrderAttemptKey) {
        val execution = orderRepository.getExecution(key) ?: return
        if (execution.hasProviderDeposit || execution.isSimulated) return
        when (execution.status) {
            Status.AWAITING_DEPOSIT, Status.UNKNOWN -> Unit
            Status.CONFIRMING, Status.EXCHANGING, Status.COMPLETED, Status.REFUNDED,
            Status.FAILED, Status.ON_HOLD, Status.EXPIRED, Status.DEPOSIT_FAILED, Status.DEPOSIT_BLOCKED -> return
        }
        val signedHash = execution.signedHash ?: return
        when (depositTransferStatusSource.findStatus(execution, signedHash)) {
            Operation.Status.COMPLETED -> orderRepository.confirmDeposit(key, signedHash)
            Operation.Status.FAILED -> orderRepository.rejectDeposit(key, signedHash)
            Operation.Status.PENDING, null -> Unit
        }
    }
}
