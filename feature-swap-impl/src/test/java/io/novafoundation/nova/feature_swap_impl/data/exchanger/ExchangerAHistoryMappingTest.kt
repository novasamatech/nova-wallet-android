package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.BlockReason
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.Submission
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal.State
import io.novafoundation.nova.core_db.model.ExchangerAOrderWithStatusLocal
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryEntry.Status
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExchangerAHistoryMappingTest {

    @Test
    fun `a quote reservation becomes history only after the provider ID is stored`() {
        val pending = order().copy(created = null)
        assertNull(ExchangerAOrderWithStatusLocal(pending, null).toHistoryEntry())

        val entry = requireNotNull(ExchangerAOrderWithStatusLocal(order(), null).toHistoryEntry())
        assertEquals(SwapHistoryItemId(17, "review"), entry.id)
        assertTrue(entry.isActive)
        assertEquals(SwapHistoryReceive.Estimated(BigDecimal("0.012")), entry.receive)
    }

    @Test
    fun `a blocked order remains visible and can refresh without showing an active deposit`() {
        val blocked = order().copy(
            created = ExchangerAOrderLocal.Created("provider-id", null, BlockReason.INVALID_DEPOSIT_ADDRESS)
        )
        for (provider in listOf(null, status(State.AWAITING_DEPOSIT), status(State.UNKNOWN))) {
            val entry = requireNotNull(ExchangerAOrderWithStatusLocal(blocked, provider).toHistoryEntry())
            assertEquals(Status.FAILED, entry.status)
            assertFalse(entry.isActive)
            assertFalse(requireNotNull(ExchangerAOrderWithStatusLocal(blocked, provider).toExecution()).isFinished)
        }

        val processing = requireNotNull(ExchangerAOrderWithStatusLocal(blocked, status(State.EXCHANGING)).toHistoryEntry())
        assertEquals(Status.PENDING, processing.status)
        assertTrue(processing.isActive)
        val completed = requireNotNull(ExchangerAOrderWithStatusLocal(blocked, status(State.COMPLETED)).toHistoryEntry())
        assertEquals(Status.COMPLETED, completed.status)
        assertFalse(completed.isActive)
        assertEquals(SwapHistoryReceive.Unknown, completed.receive)

        val deposit = status(State.UNKNOWN).copy(depositClosed = true, actualPayAmount = "1.5", depositTxHash = "deposit")
        val unknown = requireNotNull(ExchangerAOrderWithStatusLocal(blocked, deposit).toHistoryEntry())
        assertEquals(Status.UNKNOWN, unknown.status)
        assertTrue(unknown.isActive)
    }

    @Test
    fun `a signed deposit keeps its tracked outcome when the saved instructions are blocked`() {
        val signed = order().copy(
            created = ExchangerAOrderLocal.Created("provider-id", null, BlockReason.NOT_AWAITING_DEPOSIT),
            submission = Submission(Submission.State.BROADCASTING, "signer", 1, "hash"),
        )
        val entry = requireNotNull(ExchangerAOrderWithStatusLocal(signed, null).toHistoryEntry())
        assertEquals(Status.PENDING, entry.status)
        assertTrue(entry.isActive)
        assertEquals("hash", ExchangerAOrderWithStatusLocal(signed, null).toExecution()?.signedHash)
    }

    @Test
    fun `creation time stays fixed and legacy records preserve missing dates`() {
        val local = order().copy(createdAt = 100)
        assertEquals(100L, ExchangerAOrderWithStatusLocal(local, status(State.CONFIRMING).copy(createdAt = 90)).toHistoryEntry()?.createdAt)
        assertEquals(90L, ExchangerAOrderWithStatusLocal(order(), status(State.CONFIRMING).copy(createdAt = 90)).toHistoryEntry()?.createdAt)
        assertNull(ExchangerAOrderWithStatusLocal(order(), null).toHistoryEntry()?.createdAt)
    }

    @Test
    fun `history reads final payout and refund facts from the execution status owner`() {
        val provider = status(State.REFUNDED).copy(refundAmount = "1.4", refundTxHash = "refund")
        val entry = requireNotNull(ExchangerAOrderWithStatusLocal(order(), provider).toHistoryEntry())
        assertEquals(Status.REFUNDED, entry.status)
        assertEquals(SwapHistoryReceive.Refunded(BigDecimal("1.4")), entry.receive)
        assertFalse(entry.isActive)
        assertEquals(SwapHistoryReceive.Unknown, ExchangerAOrderWithStatusLocal(order(), provider.copy(refundAmount = null)).toHistoryEntry()?.receive)
    }

    private fun order() = ExchangerAOrderLocal(
        metaId = 17,
        reviewId = "review",
        payChainId = "asset-hub",
        payAssetId = 1,
        receiveChainId = "bittensor",
        receiveAssetId = 0,
        payAmount = "1.5",
        estimatedReceiveAmount = "0.012",
        payoutAddress = "recipient",
        refundAddress = "refund",
        created = ExchangerAOrderLocal.Created(
            "provider-id",
            ExchangerAOrderLocal.Deposit(10, "deposit"),
            amounts = ExchangerAOrderLocal.Amounts("1.5", "0.012"),
        ),
    )

    private fun status(state: State) = ExchangerAOrderStatusLocal(
        orderId = "provider-id",
        state = state,
        depositClosed = state != State.AWAITING_DEPOSIT && state != State.UNKNOWN,
        pollAfterSeconds = 10,
        expectedPayAmount = null,
        expectedReceiveAmount = null,
        actualPayAmount = null,
        actualReceiveAmount = null,
        refundAmount = null,
        depositTxHash = null,
        payoutTxHash = null,
        refundTxHash = null,
        createdAt = null,
        updatedAt = null,
    )
}
