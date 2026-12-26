package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrder
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import io.novafoundation.nova.feature_swap_impl.domain.history.createHistoryAsset
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.BlockReason
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.Submission
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal.State
import io.novafoundation.nova.core_db.model.ExchangerAOrderWithStatus
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapHistoryState
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.DepositState
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord.Status
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExchangerAHistoryMappingTest {

    @Test
    fun `a zero EVM destination blocks both a new provider order and an unpaid order on retry`() {
        val chain = mock(Chain::class.java)
        `when`(chain.isEthereumBased).thenReturn(true)
        val pay = mock(Chain.Asset::class.java)
        `when`(pay.type).thenReturn(Chain.Asset.Type.EvmNative)
        val zero = "0x" + "00".repeat(20)
        val saved = order()
        val created = requireNotNull(saved.created)
        val invalid = saved.copy(created = created.copy(deposit = ExchangerAOrderLocal.Deposit(10, zero)))
        val response = ExchangerACreatedOrderRemote(
            orderId = created.orderId,
            orderKey = "k1_iSKoOyjcf69wGVFavLgErQ",
            state = "awaiting_deposit",
            pollAfterSeconds = 10,
            depositAddress = zero,
            payAmount = saved.payAmount,
            receiveAmount = saved.estimatedReceiveAmount,
            payoutAddress = saved.payoutAddress,
            refundAddress = saved.refundAddress
        )
        val status = ExchangerAOrderStatusRemote(
            orderId = created.orderId,
            state = response.state,
            pollAfterSeconds = response.pollAfterSeconds,
            payAmount = ExchangerAOrderStatusRemote.Amount(expected = response.payAmount, actual = null),
            receiveAmount = ExchangerAOrderStatusRemote.Amount(expected = response.receiveAmount, actual = null),
            depositAddress = zero,
            payoutAddress = response.payoutAddress,
            refundAddress = response.refundAddress,
            depositTxHash = null,
            payoutTxHash = null,
            refund = ExchangerAOrderStatusRemote.Refund(amount = null, txHash = null),
            createdAt = null,
            updatedAt = null
        )

        val orders = listOf(response.mapToCreatedOrder(saved, chain), status.mapToCreatedOrder(invalid, pay))
        orders.forEach { order ->
            assertEquals(ExternalSwapOrder.BlockReason.INVALID_DEPOSIT_ADDRESS, (order as ExternalSwapOrder.Blocked).reason)
        }
    }

    @Test
    fun `only equivalent Ethereum addresses can differ in case`() {
        val lower = "0x52908400098527886e0f7030069857d2e4169ee7"
        val checksum = "0x52908400098527886E0F7030069857D2E4169EE7"
        assertTrue(lower.matchesOrderAddress(checksum))
        assertFalse(lower.matchesOrderAddress(checksum.dropLast(1) + "8"))
        val ss58 = "5GrwvaEF5zXb26Fz9rcQpDWS57CtERHpNehXCPcNoHGKutQY"
        assertTrue(ss58.matchesOrderAddress(ss58))
        assertFalse(ss58.matchesOrderAddress(ss58.lowercase()))
    }

    @Test
    fun `unpaid signing and uncertain submissions remain explicit in execution`() {
        val original = order()
        val awaiting = ExchangerAOrderWithStatus(order = original, status = null)
        assertEquals(DepositState.ReadyToSubmit, awaiting.toExecution()?.depositState)

        val signing = Submission(state = Submission.State.SIGNING, signingOwner = "signer", attempt = 1)
        assertEquals(DepositState.Signing, ExchangerAOrderWithStatus(order = original.copy(submission = signing), status = null).toExecution()?.depositState)
        assertEquals(
            DepositState.ReadyToSubmit,
            ExchangerAOrderWithStatus(
                order = original.copy(submission = signing.copy(state = Submission.State.CANCELLED)),
                status = null
            ).toExecution()?.depositState
        )

        val broadcasting = signing.copy(state = Submission.State.BROADCASTING, transactionHash = "signed")
        val signed = ExchangerAOrderWithStatus(order = original.copy(submission = broadcasting), status = null)
        assertEquals(DepositState.SubmissionUnknown, signed.toExecution()?.depositState)
        assertEquals(
            DepositState.Submitted,
            ExchangerAOrderWithStatus(
                order = original.copy(submission = broadcasting.copy(state = Submission.State.SUBMITTED)),
                status = null
            ).toExecution()?.depositState
        )
        assertEquals(
            DepositState.Rejected,
            ExchangerAOrderWithStatus(
                order = original.copy(submission = broadcasting.copy(state = Submission.State.REJECTED)),
                status = null
            ).toExecution()?.depositState
        )
    }

    @Test
    fun `a provider-confirmed deposit closes submission readiness without a local hash`() {
        val saved = ExchangerAOrderWithStatus(order = order(), status = status(State.CONFIRMING))
        assertEquals(DepositState.ProviderConfirmed, saved.toExecution()?.depositState)
        val unknown = ExchangerAOrderWithStatus(order = order(), status = status(State.UNKNOWN).copy(depositClosed = true))
        assertEquals(DepositState.ProviderConfirmed, unknown.toExecution()?.depositState)
    }

    @Test
    fun `an unknown response keeps a previous deposit confirmation without requiring amounts or hashes`() {
        val response = ExchangerAOrderStatusRemote(
            orderId = "provider-id",
            state = "new_provider_status",
            pollAfterSeconds = 10,
            payAmount = ExchangerAOrderStatusRemote.Amount(expected = null, actual = null),
            receiveAmount = ExchangerAOrderStatusRemote.Amount(expected = null, actual = null),
            depositAddress = null,
            payoutAddress = null,
            refundAddress = null,
            depositTxHash = null,
            payoutTxHash = null,
            refund = ExchangerAOrderStatusRemote.Refund(amount = null, txHash = null),
            createdAt = null,
            updatedAt = null,
        )

        for (state in listOf(State.AWAITING_DEPOSIT, State.CONFIRMING, State.EXCHANGING)) {
            val saved = ExchangerAOrderWithStatus(order = order(), status = status(state))
            val updated = ExchangerAOrderWithStatus(order = saved.order, status = response.mapToStatus(saved))
            val record = updated.toHistoryRecord("swap")

            assertEquals(Status.UNKNOWN, record.status)
            assertEquals(state != State.AWAITING_DEPOSIT, requireNotNull(record.externalExecution).hasProviderDeposit)
            assertEquals(state == State.AWAITING_DEPOSIT, record.needsTrackingRecovery)
        }
    }

    @Test
    fun `a saved hash cannot become ready for a second deposit through cancellation`() {
        val cancelled = Submission(state = Submission.State.CANCELLED, signingOwner = "signer", attempt = 1, transactionHash = "signed")
        val saved = ExchangerAOrderWithStatus(order = order().copy(submission = cancelled), status = null)
        assertEquals(DepositState.SubmissionUnknown, saved.toExecution()?.depositState)
    }

    @Test
    fun `a prepared swap remains visible before the provider ID is stored`() {
        val pending = order().copy(created = null)
        assertEquals(Status.UNKNOWN, ExchangerAOrderWithStatus(pending, null).toHistoryRecord("swap").status)
        assertTrue(ExchangerAOrderWithStatus(pending, null).toHistoryRecord("swap").isActive)

        val record = requireNotNull(ExchangerAOrderWithStatus(order(), null).toHistoryRecord("swap"))
        assertEquals(SwapHistoryItemId(17, "swap"), record.id)
        assertTrue(record.isActive)
        assertEquals(SwapHistoryReceive.Estimated(BigDecimal("0.012")), record.receive)
    }

    @Test
    fun `a blocked order remains visible and can refresh without showing an active deposit`() {
        val blocked = order().copy(
            created = ExchangerAOrderLocal.Created("provider-id", null, BlockReason.INVALID_DEPOSIT_ADDRESS)
        )
        for (provider in listOf(null, status(State.AWAITING_DEPOSIT), status(State.UNKNOWN))) {
            val record = requireNotNull(ExchangerAOrderWithStatus(blocked, provider).toHistoryRecord("swap"))
            assertEquals(Status.FAILED, record.status)
            assertFalse(record.isActive)
            assertFalse(requireNotNull(ExchangerAOrderWithStatus(blocked, provider).toExecution()).isFinished)
        }

        val processing = requireNotNull(ExchangerAOrderWithStatus(blocked, status(State.EXCHANGING)).toHistoryRecord("swap"))
        assertEquals(Status.PENDING, processing.status)
        assertTrue(processing.isActive)
        val completed = requireNotNull(ExchangerAOrderWithStatus(blocked, status(State.COMPLETED)).toHistoryRecord("swap"))
        assertEquals(Status.COMPLETED, completed.status)
        assertFalse(completed.isActive)
        assertEquals(SwapHistoryReceive.Unknown, completed.receive)

        val deposit = status(State.UNKNOWN).copy(depositClosed = true, actualPayAmount = "1.5", depositTxHash = "deposit")
        val unknown = requireNotNull(ExchangerAOrderWithStatus(blocked, deposit).toHistoryRecord("swap"))
        assertEquals(Status.UNKNOWN, unknown.status)
        assertTrue(unknown.isActive)
    }

    @Test
    fun `a signed deposit keeps its tracked outcome when the saved instructions are blocked`() {
        val signed = order().copy(
            created = ExchangerAOrderLocal.Created("provider-id", null, BlockReason.NOT_AWAITING_DEPOSIT),
            submission = Submission(Submission.State.BROADCASTING, "signer", 1, "hash"),
        )
        val record = requireNotNull(ExchangerAOrderWithStatus(signed, null).toHistoryRecord("swap"))
        assertEquals(Status.PENDING, record.status)
        assertTrue(record.isActive)
        assertEquals("hash", ExchangerAOrderWithStatus(signed, null).toExecution()?.signedHash)
    }

    @Test
    fun `order timestamps do not replace the original swap confirmation time`() {
        val local = order().copy(createdAt = 100)
        assertEquals(1234L, ExchangerAOrderWithStatus(local, status(State.CONFIRMING).copy(createdAt = 90)).toHistoryRecord("swap").createdAt)
        assertEquals(1234L, ExchangerAOrderWithStatus(order(), null).toHistoryRecord("swap").createdAt)
    }

    @Test
    fun `history reads final payout and refund facts from the execution status owner`() {
        val provider = status(State.REFUNDED).copy(refundAmount = "1.4", refundTxHash = "refund")
        val record = requireNotNull(ExchangerAOrderWithStatus(order(), provider).toHistoryRecord("swap"))
        assertEquals(Status.REFUNDED, record.status)
        assertEquals(SwapHistoryReceive.Refunded(BigDecimal("1.4")), record.receive)
        assertFalse(record.isActive)
        assertEquals(
            SwapHistoryReceive.Unknown,
            ExchangerAOrderWithStatus(order(), provider.copy(refundAmount = null)).toHistoryRecord("swap")?.receive
        )
    }

    private fun ExchangerAOrderWithStatus.toHistoryRecord(swapId: String): SwapHistoryRecord {
        val edge = SwapHistoryStep.RouteEdge(
            exchangeType = SwapExchangeType.EXCHANGER_A,
            assetIn = createHistoryAsset(
                id = FullChainAssetId(chainId = order.payChainId, assetId = order.payAssetId),
                symbol = "DOT",
                precision = 10
            ),
            assetOut = createHistoryAsset(
                id = FullChainAssetId(chainId = order.receiveChainId, assetId = order.receiveAssetId),
                symbol = "TAO",
                precision = 9
            ),
            poolId = null,
        )
        val key = OrderAttemptKey(order.metaId, OrderAttemptId.fromString(order.orderAttemptId))
        val historyState = toExecution()?.let(ExternalSwapHistoryState::Created) ?: ExternalSwapHistoryState.CreationPending
        val record = SwapHistoryRecord(
            id = SwapHistoryItemId(order.metaId, swapId),
            amountIn = order.payAmount.toBigDecimal(),
            estimatedAmountOut = order.estimatedReceiveAmount.toBigDecimal(),
            createdAt = 1234,
            steps = listOf(
                SwapHistoryStep.ExchangerA(
                    route = listOf(edge),
                    attempts = listOf(SwapHistoryStep.ExchangerA.OrderAttempt(attemptIndex = 0, key = key, state = historyState)),
                )
            ),
        )
        return record
    }

    private fun order() = ExchangerAOrderLocal(
        metaId = 17,
        orderAttemptId = "review",
        payChainId = "asset-hub",
        payAssetId = 1,
        receiveChainId = "bittensor",
        receiveAssetId = 0,
        exchangerPayAssetId = 1,
        exchangerReceiveAssetId = 0,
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
