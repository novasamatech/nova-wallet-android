package io.novafoundation.nova.core_db.dao

import io.novafoundation.nova.core_db.AppDatabase
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.Submission
import io.novafoundation.nova.core_db.model.operation.EvmTransferTrackingLocal
import io.novafoundation.nova.core_db.model.operation.EvmTransferTrackingLocal.Purpose
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal.Source
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal.Source.APP
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal.Source.REMOTE
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal.Status
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal.Status.COMPLETED
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal.Status.FAILED
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal.Status.PENDING
import io.novafoundation.nova.core_db.model.operation.OperationJoin
import io.novafoundation.nova.core_db.model.operation.OperationLocal
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class EvmTransferTrackingDaoTest : DaoTest<OperationDao>(AppDatabase::operationDao) {

    @Test
    fun depositOrderTrackingAndHistoryCommitOrRollBackTogether() = runBlocking {
        val owner = db.metaAccountDao().insertMetaAccount(testMetaAccount())
        val orders = db.exchangerAOrderDao()
        val deposit = tracking(nonce = BigInteger.ONE).copy(purpose = Purpose.SWAP_DEPOSIT)
        val draft = transfer(id = "evm:0x1234")
        val order = ExchangerAOrderLocal(
            metaId = owner,
            orderAttemptId = "attempt",
            payChainId = deposit.chainId,
            payAssetId = 0,
            receiveChainId = "bittensor",
            receiveAssetId = 0,
            exchangerPayAssetId = 0,
            exchangerReceiveAssetId = 0,
            payAmount = "1",
            estimatedReceiveAmount = "2",
            payoutAddress = "recipient",
            refundAddress = deposit.sender,
            created = ExchangerAOrderLocal.Created(
                orderId = "provider-id",
                deposit = ExchangerAOrderLocal.Deposit(pollAfterSeconds = 10, depositAddress = "receiver"),
                amounts = ExchangerAOrderLocal.Amounts(payAmount = "1", receiveAmount = "2"),
            ),
            submission = Submission(state = Submission.State.SIGNING, signingOwner = "owner", attempt = 1),
        )
        assertTrue(orders.insertIfAbsent(order))
        val recordHash: suspend () -> Unit = { orders.recordSignedHash(owner, order.orderAttemptId, deposit.hash) }
        val failure = runCatching {
            dao.reserveEvmDeposit(
                tracking = deposit,
                draft = draft,
            ) {
                recordHash()
                error("Abort before commit")
            }
        }.exceptionOrNull()
        assertEquals("Abort before commit", failure?.message)
        assertEquals(order, orders.find(owner, order.orderAttemptId))
        assertTrue(dao.observePendingEvmTransfers().first().isEmpty())
        assertTrue(dao.observe("sender", deposit.chainId, 0).first().isEmpty())

        assertTrue(dao.reserveEvmDeposit(deposit, draft, recordHash))
        val signed = orders.find(owner, order.orderAttemptId)?.submission
        assertEquals(Submission.State.BROADCASTING, signed?.state)
        assertEquals(deposit.hash, signed?.transactionHash)
        assertEquals(deposit, dao.observePendingEvmTransfers().first().single())
        assertEquals(PENDING, history().base.status)

        val recordRejection: suspend () -> Unit = {
            orders.reconcileSubmission(owner, order.orderAttemptId, deposit.hash, listOf(Submission.State.BROADCASTING), Submission.State.REJECTED)
        }
        val rejectionFailure = runCatching {
            dao.discardRejectedEvmSubmission(
                chainId = deposit.chainId,
                hash = deposit.hash,
            ) {
                recordRejection()
                error("Abort rejection")
            }
        }.exceptionOrNull()
        assertEquals("Abort rejection", rejectionFailure?.message)
        assertEquals(signed, orders.find(owner, order.orderAttemptId)?.submission)
        assertEquals(deposit, dao.observePendingEvmTransfers().first().single())
        assertEquals(PENDING, history().base.status)

        assertTrue(dao.discardRejectedEvmSubmission(deposit.chainId, deposit.hash, recordRejection))
        assertEquals(Submission.State.REJECTED, orders.find(owner, order.orderAttemptId)?.submission?.state)
        assertTrue(dao.observePendingEvmTransfers().first().isEmpty())
        assertTrue(dao.observe("sender", deposit.chainId, 0).first().isEmpty())
    }

    @Test
    fun aDepositRequiresItsOwnReservationAndReceiptEvenWithIndexedSuccess() = runBlocking {
        val deposit = tracking(nonce = BigInteger.ONE).copy(purpose = Purpose.SWAP_DEPOSIT)
        val draft = transfer(id = "evm:0x1234")
        var writes = 0
        val recordHash: suspend () -> Unit = { writes++ }
        assertTrue(dao.reserveEvmDeposit(deposit, draft, recordHash))
        assertFalse(dao.reserveEvmDeposit(deposit, draft, recordHash))
        assertEquals(1, writes)
        dao.insert(transfer(id = "indexed", source = REMOTE, status = COMPLETED))
        val page = dao.reconcileIndexedPage(deposit.chainId, listOf(deposit.hash), mapOf(deposit.hash to BigInteger.TEN))
        assertTrue(page.isEmpty())
        assertEquals(deposit, dao.observePendingEvmTransfers().first().single())
        val reject: suspend () -> Unit = { error("An indexed transfer requires reconciliation") }
        assertFalse(dao.discardRejectedEvmSubmission(deposit.chainId, deposit.hash, reject))

        dao.resolveEvmTransfer(deposit.chainId, deposit.hash, FAILED, BigInteger.ONE, "block", 42.toBigInteger())
        val receipt = dao.observeResolvedEvmSubmission(deposit.chainId, deposit.hash).first()
        assertEquals(FAILED, receipt?.status)
        assertEquals(BigInteger.ONE, receipt?.fee)
        assertEquals("block", receipt?.blockHash)
        assertFalse(dao.reserveEvmDeposit(deposit, draft, recordHash))
        assertEquals(1, writes)
    }

    @Test
    fun resolvedTransferSurvivesLateIndexerPendingAndIndexerRemoval() = runBlocking {
        dao.reserveEvmTransfer(tracking(nonce = 4.toBigInteger()), transfer(id = "evm:0x1234"))

        assertEquals(4.toBigInteger(), dao.observePendingEvmTransfers().first().single().nonce)
        assertEquals(PENDING, history().base.status)

        dao.resolveEvmTransfer("ethereum", "0x1234", COMPLETED, 17.toBigInteger(), "0x5678", 22.toBigInteger())
        dao.insertFromRemote("sender", "ethereum", 0, listOf(transfer(id = "0x1234", source = REMOTE)))
        assertTrue(dao.observePendingEvmTransfers().first().isEmpty())

        val indexed = history()
        assertEquals("0x1234", indexed.base.id)
        assertEquals(COMPLETED, indexed.base.status)
        assertEquals(17.toBigInteger(), indexed.transfer?.fee)
        assertEquals("0x5678", indexed.evmBlockHash)
        assertEquals(22.toBigInteger(), indexed.evmBlockNumber)

        dao.insertFromRemote("sender", "ethereum", 0, emptyList())

        val fallback = history()
        assertEquals("evm:0x1234", fallback.base.id)
        assertEquals(COMPLETED, fallback.base.status)
        assertEquals(17.toBigInteger(), fallback.transfer?.fee)
    }

    @Test
    fun droppedResultIsScopedByChainAndDoesNotReplaceIndexedSuccess() = runBlocking {
        dao.reserveEvmTransfer(tracking(nonce = 4.toBigInteger()), transfer(id = "evm:0x1234"))
        dao.insert(transfer(id = "0x1234", chainId = "different-chain"))
        dao.resolveEvmTransfer("ethereum", "0x1234", FAILED, 0.toBigInteger(), null, null, dropped = true)

        assertEquals(FAILED, history().base.status)
        assertEquals(0.toBigInteger(), history().transfer?.fee)
        assertEquals(PENDING, dao.observe("sender", "different-chain", 0).first().single().base.status)

        val successful = transfer(id = "0x1234", source = REMOTE, status = COMPLETED)
        dao.insertFromRemote("sender", "ethereum", 0, listOf(successful))

        assertEquals(COMPLETED, history().base.status)
        assertEquals(2.toBigInteger(), history().transfer?.fee)

        dao.insertFromRemote("sender", "ethereum", 0, emptyList())

        assertEquals(COMPLETED, history().base.status)
        assertEquals(2.toBigInteger(), history().transfer?.fee)
    }

    @Test
    fun legacyPendingRowIsAdoptedWithoutAddingADuplicateOrInventingANonce() = runBlocking {
        dao.insert(transfer(id = "remote", chainId = "different-chain", source = REMOTE))
        assertTrue(dao.observeLegacyPendingTransfers().first().isEmpty())
        dao.insert(transfer(id = "0x1234"))
        val legacy = dao.observeLegacyPendingTransfers().first().single()

        dao.adoptLegacyEvmTransfer(legacy, transfer(id = "evm:0x1234"), tracking(nonce = null))

        assertTrue(dao.observeLegacyPendingTransfers().first().isEmpty())
        assertNull(dao.observePendingEvmTransfers().first().single().nonce)
        assertEquals("evm:0x1234", history().base.id)
    }

    @Test
    fun tracksGiftSpendsWithoutCreatingHistoryAndReplaysTheTerminalResult() = runBlocking {
        val spend = tracking(nonce = BigInteger.ONE).copy(purpose = Purpose.GIFT_SPEND)
        dao.reserveEvmTransfer(spend)

        assertTrue(dao.observe("sender", "ethereum", 0).first().isEmpty())
        assertNull(dao.observeResolvedEvmSubmission("ethereum", spend.hash).first())
        dao.resolveEvmTransfer("ethereum", spend.hash, FAILED, 17.toBigInteger(), "block", 22.toBigInteger())
        dao.reserveEvmTransfer(spend.copy(submittedAt = 999L))

        val expected = spend.copy(status = FAILED, fee = 17.toBigInteger(), blockHash = "block", blockNumber = 22.toBigInteger())
        assertEquals(expected, dao.observeResolvedEvmSubmission("ethereum", spend.hash).first())
        assertTrue(dao.observePendingEvmTransfers().first().isEmpty())
        assertTrue(dao.observe("sender", "ethereum", 0).first().isEmpty())
    }

    @Test
    fun attachesHistoryAfterResolutionAndKeepsTheOriginalSubmissionOnRepeatedRegistration() = runBlocking {
        val tracked = tracking(nonce = BigInteger.ONE)
        dao.reserveEvmTransfer(tracked)
        dao.resolveEvmTransfer("ethereum", tracked.hash, COMPLETED, 17.toBigInteger(), "block", 22.toBigInteger())

        val funding = transfer(id = "evm:0x1234")
        dao.reserveEvmTransfer(tracked, funding)
        val retry = OperationLocal(funding.base.copy(time = 999L), funding.type)
        dao.reserveEvmTransfer(tracked.copy(submittedAt = 999L), retry)

        assertEquals(funding.base.time, history().base.time)
        assertEquals(COMPLETED, history().base.status)
        assertEquals(17.toBigInteger(), history().transfer?.fee)
        assertEquals("block", history().evmBlockHash)
    }

    @Test
    fun findsOnlyTheLatestPendingGiftSpendForItsChainAndAddress() = runBlocking {
        val older = tracking(nonce = BigInteger.ONE).copy(sender = "0xAbCd", purpose = Purpose.GIFT_SPEND)
        val newer = older.copy(hash = "0x4567", submittedAt = 456L, recipient = "0xaaaa")
        dao.reserveEvmTransfer(older)
        dao.reserveEvmTransfer(newer)
        dao.reserveEvmTransfer(older.copy(chainId = "other-chain", hash = "0xcccc", submittedAt = 888L))
        dao.reserveEvmTransfer(older.copy(sender = "0xffff", hash = "0xffff", submittedAt = 999L))

        dao.reserveEvmTransfer(newer.copy(recipient = "0xffff"))
        assertEquals(newer, dao.pendingEvmSubmission("ethereum", "0xabcd"))
        dao.resolveEvmTransfer("ethereum", newer.hash, COMPLETED, null, "block", null)
        assertEquals(older, dao.pendingEvmSubmission("ethereum", "0xABCD"))
        dao.reserveEvmTransfer(older.copy(recipient = "0xbbbb"))
        assertEquals("0xbbbb", dao.pendingEvmSubmission("ethereum", "0xABCD")?.recipient)
        dao.resolveEvmTransfer("ethereum", older.hash, FAILED, BigInteger.ZERO, null, null)
        assertNull(dao.pendingEvmSubmission("ethereum", "0xAbcd"))
    }

    @Test
    fun reservesOnlyOnceAndOnlyDiscardsAStillPendingRejection() = runBlocking {
        val submission = tracking(nonce = BigInteger.ONE).copy(recipient = "recipient", purpose = Purpose.GIFT_FUNDING)
        val draft = transfer(id = "evm:0x1234")
        assertTrue(dao.reserveEvmTransfer(submission, draft))
        assertFalse(dao.reserveEvmTransfer(submission, draft))
        assertEquals(draft.base.id, history().base.id)
        assertFalse(dao.discardRejectedEvmSubmission("elsewhere", submission.hash))
        assertEquals(submission, dao.observePendingEvmTransfers().first().single())

        assertTrue(dao.discardRejectedEvmSubmission(submission.chainId, submission.hash))
        assertTrue(dao.observePendingEvmTransfers().first().isEmpty())
        assertTrue(dao.observe("sender", "ethereum", 0).first().isEmpty())

        assertTrue(dao.reserveEvmTransfer(submission, draft))
        dao.insert(transfer(id = "indexed", source = REMOTE, status = COMPLETED))
        assertFalse(dao.reserveEvmTransfer(submission))
        assertFalse(dao.discardRejectedEvmSubmission(submission.chainId, submission.hash))
        assertEquals(COMPLETED, dao.observeResolvedEvmSubmission(submission.chainId, submission.hash).first()?.status)
        assertEquals("indexed", history().base.id)
        dao.insertFromRemote("sender", "ethereum", 0, emptyList())
        assertEquals(draft.base.id, history().base.id)
        assertEquals(COMPLETED, history().base.status)
    }

    @Test
    fun indexedSuccessCompletesWaiterAndSurvivesRefreshUntilReceiptEnrichesIt() = runBlocking {
        val tracked = tracking(nonce = BigInteger.ONE).copy(submittedAt = System.currentTimeMillis())
        dao.reserveEvmTransfer(tracked, transfer(id = "evm:0x1234"))
        dao.insertFromRemote("sender", "ethereum", 0, listOf(transfer(id = "indexed", source = REMOTE, status = COMPLETED)))
        dao.insertFromRemote("sender", "ethereum", 0, emptyList())

        val indexed = dao.observeResolvedEvmSubmission("ethereum", tracked.hash).first()!!
        assertEquals(COMPLETED, indexed.status)
        assertEquals(indexed, dao.observePendingEvmTransfers().first().single())
        assertEquals(COMPLETED, history().base.status)
        assertEquals(2.toBigInteger(), history().transfer?.fee)
        dao.resolveEvmTransfer(
            chainId = "ethereum",
            hash = tracked.hash,
            status = FAILED,
            fee = BigInteger.ZERO,
            blockHash = null,
            blockNumber = null,
            dropped = true
        )
        assertEquals(indexed, dao.observeResolvedEvmSubmission("ethereum", tracked.hash).first())

        dao.resolveEvmTransfer(
            chainId = "ethereum",
            hash = tracked.hash,
            status = COMPLETED,
            fee = 17.toBigInteger(),
            blockHash = "block",
            blockNumber = 42.toBigInteger()
        )
        assertEquals("block", history().evmBlockHash)
        assertEquals(42.toBigInteger(), history().evmBlockNumber)
        assertEquals(17.toBigInteger(), history().transfer?.fee)
        assertTrue(dao.observePendingEvmTransfers().first().isEmpty())
    }

    @Test
    fun pageConfirmationCanArriveBeforeReceiptAndReceiptCanRevertWithoutBlockHash() = runBlocking {
        val original = tracking(nonce = BigInteger.ONE)
        dao.reserveEvmTransfer(original)
        val result = dao.reconcileIndexedPage(
            chainId = original.chainId,
            hashes = listOf(original.hash),
            confirmedFees = mapOf(original.hash to BigInteger.TEN)
        ).single()
        assertEquals(COMPLETED, result.status)
        assertEquals(BigInteger.TEN, result.fee)
        assertTrue(dao.observePendingEvmTransfers().first().isEmpty())

        val reverted = original.copy(hash = "0xab")
        dao.reserveEvmTransfer(reverted)
        dao.resolveEvmTransfer(
            chainId = reverted.chainId,
            hash = reverted.hash,
            status = FAILED,
            fee = BigInteger.ZERO,
            blockHash = null,
            blockNumber = null,
            dropped = true
        )
        assertTrue(dao.observeResolvedEvmSubmission(reverted.chainId, reverted.hash).first()!!.dropped)
        dao.resolveEvmTransfer(
            chainId = reverted.chainId,
            hash = reverted.hash,
            status = FAILED,
            fee = BigInteger.ONE,
            blockHash = null,
            blockNumber = null
        )
        val receipt = dao.reconcileIndexedPage(
            chainId = reverted.chainId,
            hashes = listOf(reverted.hash),
            confirmedFees = mapOf(reverted.hash to BigInteger.TEN)
        ).single()
        assertFalse(receipt.dropped)
        assertEquals(FAILED, receipt.status)
        assertEquals(BigInteger.ONE, receipt.fee)
    }

    @Test
    fun looksUpFundingByGiftAndSuccessfulSpendsBySender() = runBlocking {
        val funding = tracking(nonce = BigInteger.ONE).copy(purpose = Purpose.GIFT_FUNDING, recipient = "0xAb")
        dao.reserveEvmTransfer(funding)
        dao.reserveEvmTransfer(funding.copy(hash = "0x22", submittedAt = 200, purpose = Purpose.NORMAL))
        dao.reserveEvmTransfer(funding.copy(hash = "0x33", submittedAt = 300, chainId = "other"))
        assertEquals(funding, dao.observeGiftFunding("ethereum", "0xaB").first())
        assertNull(dao.pendingEvmSubmission("ethereum", funding.sender))
        assertNull(dao.observeSuccessfulGiftSpend("ethereum", funding.sender).first())

        val spend = funding.copy(hash = "0x44", sender = "0xAb", purpose = Purpose.GIFT_SPEND)
        dao.reserveEvmTransfer(spend)
        dao.resolveEvmTransfer(
            chainId = spend.chainId,
            hash = spend.hash,
            status = COMPLETED,
            fee = BigInteger.TEN,
            blockHash = "block",
            blockNumber = BigInteger.ONE
        )
        assertEquals(spend.hash, dao.observeSuccessfulGiftSpend("ethereum", "0xAB").first()?.hash)
        assertNull(dao.observeSuccessfulGiftSpend("other", "0xAB").first())
    }

    private suspend fun history(): OperationJoin = dao.observe("sender", "ethereum", 0).first().single()

    private fun tracking(nonce: BigInteger?) = EvmTransferTrackingLocal(
        chainId = "ethereum", hash = "0x1234", sender = "sender", nonce = nonce, submittedAt = 123L
    )

    private fun transfer(
        id: String,
        chainId: String = "ethereum",
        source: Source = APP,
        status: Status = PENDING
    ): OperationLocal = OperationLocal.manualTransfer(
        hash = "0x1234",
        address = "sender",
        chainId = chainId,
        chainAssetId = 0,
        amount = 1.toBigInteger(),
        senderAddress = "sender",
        receiverAddress = "receiver",
        fee = 2.toBigInteger(),
        status = status,
        source = source,
        operationId = id,
        submittedAt = 123L
    )
}
