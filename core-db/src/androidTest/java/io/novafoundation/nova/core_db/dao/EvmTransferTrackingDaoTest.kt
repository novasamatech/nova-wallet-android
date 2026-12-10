package io.novafoundation.nova.core_db.dao

import io.novafoundation.nova.core_db.AppDatabase
import io.novafoundation.nova.core_db.model.operation.EvmTransferTrackingLocal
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class EvmTransferTrackingDaoTest : DaoTest<OperationDao>(AppDatabase::operationDao) {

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
        dao.resolveEvmTransfer("ethereum", "0x1234", FAILED, 0.toBigInteger(), null, null)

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
        dao.insert(transfer(id = "0x1234"))
        val legacy = dao.observeLegacyPendingTransfers().first().single()

        dao.adoptLegacyEvmTransfer(legacy, transfer(id = "evm:0x1234"), tracking(nonce = null))

        assertTrue(dao.observeLegacyPendingTransfers().first().isEmpty())
        assertNull(dao.observePendingEvmTransfers().first().single().nonce)
        assertEquals("evm:0x1234", history().base.id)
    }

    @Test
    fun tracksGiftSpendsWithoutCreatingHistoryAndReplaysTheTerminalResult() = runBlocking {
        val spend = tracking(nonce = BigInteger.ONE)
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
        val older = tracking(nonce = BigInteger.ONE).copy(sender = "0xAbCd")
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
        val submission = tracking(nonce = BigInteger.ONE).copy(recipient = "recipient")
        val draft = transfer(id = "evm:0x1234")
        assertTrue(dao.reserveEvmTransfer(submission, draft))
        assertFalse(dao.reserveEvmTransfer(submission, draft))
        assertEquals(draft.base.id, history().base.id)
        dao.discardRejectedEvmSubmission("elsewhere", submission.hash)
        assertEquals(submission, dao.pendingEvmSubmission(submission.chainId, submission.sender))

        dao.insert(transfer(id = "indexed", source = REMOTE, status = COMPLETED))
        dao.discardRejectedEvmSubmission(submission.chainId, submission.hash)
        assertNull(dao.pendingEvmSubmission(submission.chainId, submission.sender))
        assertEquals("indexed", history().base.id)
        dao.insertFromRemote("sender", "ethereum", 0, emptyList())
        assertTrue(dao.observe("sender", "ethereum", 0).first().isEmpty())

        assertTrue(dao.reserveEvmTransfer(submission, draft))
        dao.resolveEvmTransfer(submission.chainId, submission.hash, COMPLETED, BigInteger.ONE, "block", null)
        assertFalse(dao.reserveEvmTransfer(submission))
        dao.discardRejectedEvmSubmission(submission.chainId, submission.hash)
        assertEquals(COMPLETED, dao.observeResolvedEvmSubmission(submission.chainId, submission.hash).first()?.status)
        assertEquals(COMPLETED, history().base.status)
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
