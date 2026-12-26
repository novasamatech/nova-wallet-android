package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.feature_swap_impl.data.exchanger.DepositTransferStatusSource
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderRepository
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

class ExternalSwapDepositReconcilerTest {

    private val orderRepository = mock(ExchangerAOrderRepository::class.java)
    private val depositTransferStatusSource = mock(DepositTransferStatusSource::class.java)
    private val reconciler = ExternalSwapDepositReconciler(orderRepository, depositTransferStatusSource)
    private val key = OrderAttemptKey(12, OrderAttemptId.fromString("attempt"))
    private val order = mock(ExternalSwapExecution::class.java)
    private val hash = "signed-hash"

    @Test
    fun `not indexed and pending transactions are kept until the outcome is known`() = runTest {
        stubOrder()
        `when`(depositTransferStatusSource.findStatus(order, hash)).thenReturn(null, Operation.Status.PENDING)
        repeat(2) { reconciler.reconcile(key) }
        verify(orderRepository, never()).confirmDeposit(key, hash)
        verify(orderRepository, never()).rejectDeposit(key, hash)
    }

    @Test
    fun `a finalized transfer settles only the matching attempt and signed hash`() = runTest {
        stubOrder()
        `when`(depositTransferStatusSource.findStatus(order, hash)).thenReturn(Operation.Status.COMPLETED)
        reconciler.reconcile(key)
        verify(orderRepository).confirmDeposit(key, hash)
        verify(orderRepository, never()).rejectDeposit(key, hash)
    }

    @Test
    fun `a proven failure rejects only the journalled transaction`() = runTest {
        stubOrder()
        `when`(depositTransferStatusSource.findStatus(order, hash)).thenReturn(Operation.Status.FAILED)
        reconciler.reconcile(key)
        verify(orderRepository).rejectDeposit(key, hash)
        verify(orderRepository, never()).confirmDeposit(key, hash)
    }

    @Test
    fun `provider deposit evidence takes precedence even before the status advances`() = runTest {
        stubOrder()
        `when`(order.hasProviderDeposit).thenReturn(true)
        reconciler.reconcile(key)
        `when`(order.status).thenReturn(ExternalSwapExecution.Status.UNKNOWN)
        reconciler.reconcile(key)
        verifyNoInteractions(depositTransferStatusSource)
        verify(orderRepository, never()).rejectDeposit(key, hash)
    }

    @Test
    fun `unsigned and provider-confirmed orders do not consult the indexer`() = runTest {
        stubOrder()
        `when`(order.signedHash).thenReturn(null)
        reconciler.reconcile(key)
        `when`(order.signedHash).thenReturn(hash)
        `when`(order.status).thenReturn(ExternalSwapExecution.Status.CONFIRMING)
        reconciler.reconcile(key)
        verifyNoInteractions(depositTransferStatusSource)
    }

    private suspend fun stubOrder() {
        `when`(orderRepository.getExecution(key)).thenReturn(order)
        `when`(order.status).thenReturn(ExternalSwapExecution.Status.AWAITING_DEPOSIT)
        `when`(order.signedHash).thenReturn(hash)
    }
}
