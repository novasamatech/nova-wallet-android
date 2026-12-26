package io.novafoundation.nova.core_db.dao

import io.novafoundation.nova.core_db.converters.SwapConverters
import com.google.gson.Gson

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.novafoundation.nova.core_db.AppDatabase
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal.State
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.BlockReason
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.ReviewedDeposit
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.SpecifiedSide
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.Submission
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ExchangerAOrderDaoTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "test-orders-${UUID.randomUUID()}"
    private lateinit var db: AppDatabase
    private val dao get() = db.exchangerAOrderDao()

    @get:Rule
    val migrationHelper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    @Before
    fun open() {
        val gson = Gson()
        val swapConverters = SwapConverters(gson)
        db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(*AppDatabase.migrations)
            .addTypeConverter(swapConverters)
            .build()
    }

    @After
    fun close() {
        db.close()
        context.deleteDatabase(name)
    }

    @Test
    fun insertKeepsTheFirstRowForAReview() = runBlocking {
        val owner = db.metaAccountDao().insertMetaAccount(testMetaAccount())
        val pending = attempt(owner)
        val inserts = List(2) { async { dao.insertIfAbsent(pending) } }.awaitAll()
        assertEquals(1, inserts.count { it })

        db.close()
        open()
        assertEquals(pending, dao.find(owner, pending.orderAttemptId))
        assertFalse(dao.insertIfAbsent(pending.copy(payAmount = "5")))
        assertEquals(pending, dao.find(owner, pending.orderAttemptId))
    }

    @Test
    fun blockedOrdersRoundTripWithAndWithoutUpdatedAmounts() = runBlocking {
        val owner = db.metaAccountDao().insertMetaAccount(testMetaAccount())
        val invalidDeposit = ExchangerAOrderLocal.Created("blocked-id", deposit = null, blockReason = BlockReason.INVALID_DEPOSIT_ADDRESS)
        val outsideLimits = ExchangerAOrderLocal.Created(
            orderId = "outside-limits",
            deposit = null,
            blockReason = BlockReason.OUTSIDE_SWAP_LIMITS,
            amounts = ExchangerAOrderLocal.Amounts("1.5", "0.009"),
        )
        val orders = listOf(
            attempt(owner).copy(created = invalidDeposit),
            attempt(owner).copy(orderAttemptId = "other-review", created = outsideLimits),
        )
        for (order in orders) assertTrue(dao.insertIfAbsent(order))

        db.close()
        open()
        for (order in orders) assertEquals(order, dao.observe(owner, order.orderAttemptId).first())
    }

    @Test
    fun version76WalletCanStoreReviewedDepositAndSubmissionAfterUpgrade() = runBlocking {
        val owner = openWithVersion76Wallet()
        val pending = attempt(owner)
        assertTrue(dao.insertIfAbsent(pending))
        val signedOrder = pending.copy(
            payAssetId = -863964170,
            receiveAssetId = -1927834709,
            created = readyOrder().copy(encryptedOrderKey = "encrypted-order-key"),
            reviewedDeposit = reviewedDeposit(),
            submission = Submission(Submission.State.BROADCASTING, "signer", 2, "signed-hash"),
        )
        dao.update(signedOrder)

        db.close()
        open()
        assertEquals(signedOrder, dao.find(owner, pending.orderAttemptId))
    }

    @Test
    fun version80OrderKeepsItsDepositWithoutAnOrderKey() = runBlocking {
        db.close()
        migrationHelper.createDatabase(name, 80).use { oldDb ->
            oldDb.execSQL(
                """INSERT INTO meta_accounts(id, name, isSelected, position, type, globallyUniqueId)
                   VALUES (1, 'Wallet', 1, 0, 'SECRETS', 'wallet-id')"""
            )
            oldDb.execSQL(
                """INSERT INTO exchanger_a_orders(metaId, orderAttemptId, payChainId, payAssetId, receiveChainId, receiveAssetId,
                   payAmount, estimatedReceiveAmount, payoutAddress, refundAddress, created_orderId, created_pollAfterSeconds,
                   created_depositAddress, created_payAmount, created_receiveAmount,
                   submission_state, submission_signingOwner, submission_attempt, submission_transactionHash)
                   VALUES (1, 'review', 'asset-hub', 17, 'ethereum', 93, '1.5', '0.012', 'recipient', 'refund',
                   'provider-id', 10, 'deposit-address', '1.5', '0.012', 'SUBMITTED', 'signer', 1, 'signed-hash')"""
            )
            oldDb.execSQL(
                """INSERT INTO swaps(metaId, id, amountIn, estimatedAmountOut, requestedAmount, specifiedIn, slippage, confirmedFees)
                   VALUES (1, 'swap', '1.5', '0.012', '1.5', 1, 0.01, '[]')"""
            )
            oldDb.execSQL("INSERT INTO swap_steps(swapId, id, position, type, route) VALUES ('swap', 'step', 0, 'EXCHANGER_A', '[]')")
            oldDb.execSQL(
                """INSERT INTO swap_exchanger_a_order_links(metaId, orderAttemptId, swapId, stepId, attemptIndex)
                   VALUES (1, 'review', 'swap', 'step', 0)"""
            )
        }

        open()
        assertEquals("step", db.swapDao().findOrderLink(1L, "review")?.stepId)
        val order = requireNotNull(dao.find(1L, "review"))
        val created = requireNotNull(order.created)
        assertEquals(readyOrder(), created)
        assertNull(created.encryptedOrderKey)
        assertEquals(17, order.payAssetId)
        assertEquals(93, order.receiveAssetId)
        assertEquals(17, order.exchangerPayAssetId)
        assertEquals(93, order.exchangerReceiveAssetId)
        assertEquals("signed-hash", order.submission?.transactionHash)
        assertEquals(Submission.State.SUBMITTED, order.submission?.state)
    }

    @Test
    fun executionStatusSurvivesUpgradeAndCannotEnableASecondDeposit() = runBlocking {
        val owner = openWithVersion76Wallet()
        val encryptedKey = "encrypted-order-key"
        val order = attempt(owner).copy(
            created = readyOrder().copy(encryptedOrderKey = encryptedKey),
            submission = Submission(Submission.State.SIGNING, "signer", 1)
        )
        assertTrue(dao.insertIfAbsent(order))
        val status = ExchangerAOrderStatusLocal(
            orderId = "provider-id", state = State.COMPLETED, depositClosed = true, pollAfterSeconds = null,
            expectedPayAmount = "1.5", expectedReceiveAmount = "0.011", actualPayAmount = "1.5", actualReceiveAmount = "0.012",
            refundAmount = null, depositTxHash = "deposit", payoutTxHash = "payout", refundTxHash = null, createdAt = 10, updatedAt = 20
        )
        dao.saveStatus(status)
        db.close()
        open()

        val stored = requireNotNull(dao.findWithStatus(owner, order.orderAttemptId))
        assertEquals(status, stored.status)
        assertEquals(encryptedKey, stored.order.created?.encryptedOrderKey)
        assertFalse(stored.order.toString().contains(encryptedKey))
        assertTrue(dao.unfinishedAttempts(listOf(State.COMPLETED)).isEmpty())
        assertTrue(runCatching { dao.recordSignedHash(owner, order.orderAttemptId, "another-deposit") }.isFailure)
        assertNull(dao.find(owner, order.orderAttemptId)?.submission?.transactionHash)

        db.metaAccountDao().deleteByIds(listOf(owner))
        val count = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM exchanger_a_order_statuses").use {
            it.moveToFirst()
            it.getInt(0)
        }
        assertEquals(0, count)
    }

    @Test
    fun legacyStatesDecodeFilterAndKeepCanonicalStorageEncoding() = runBlocking {
        val owner = db.metaAccountDao().insertMetaAccount(testMetaAccount())
        val legacyStates = mapOf("completed" to State.COMPLETED, "future_state" to State.UNKNOWN, "COMPLETED" to State.UNKNOWN)
        for (storedState in legacyStates.keys) {
            val order = attempt(owner).copy(orderAttemptId = storedState, created = readyOrder().copy(orderId = storedState))
            assertTrue(dao.insertIfAbsent(order))
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO exchanger_a_order_statuses(orderId, state, depositClosed) VALUES (?, ?, 0)",
                arrayOf(storedState, storedState)
            )
        }
        db.close()
        open()

        for ((storedState, state) in legacyStates) {
            val order = requireNotNull(dao.findWithStatus(owner, storedState))
            assertEquals(state, order.status?.state)
        }
        val unfinished = setOf(ExchangerAOrderDao.AttemptId(owner, "future_state"), ExchangerAOrderDao.AttemptId(owner, "COMPLETED"))
        assertEquals(unfinished, dao.unfinishedAttempts(listOf(State.COMPLETED)).toSet())

        val unknownStatus = requireNotNull(dao.findWithStatus(owner, "COMPLETED")?.status)
        dao.saveStatus(unknownStatus.copy(state = State.COMPLETED))
        db.openHelper.readableDatabase.query(
            "SELECT state FROM exchanger_a_order_statuses WHERE orderId = ?",
            arrayOf("COMPLETED")
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("completed", cursor.getString(0))
        }
    }

    @Test
    fun deletingAPendingAttemptPreservesACreatedOrder() = runBlocking {
        val owner = db.metaAccountDao().insertMetaAccount(testMetaAccount())
        val order = attempt(owner)
        assertTrue(dao.insertIfAbsent(order))
        val updatedOrder = order.copy(created = readyOrder())
        dao.update(updatedOrder)

        dao.deletePendingAttempt(owner, order.orderAttemptId)
        assertEquals(updatedOrder, dao.find(owner, order.orderAttemptId))

        val pending = order.copy(orderAttemptId = "pending-review")
        assertTrue(dao.insertIfAbsent(pending))
        dao.deletePendingAttempt(owner, pending.orderAttemptId)
        assertNull(dao.find(owner, pending.orderAttemptId))
        assertEquals(updatedOrder, dao.find(owner, order.orderAttemptId))
    }

    @Test
    fun onlyUnsignedSigningCanBeCancelledOrRecordAHash() = runBlocking {
        val owner = db.metaAccountDao().insertMetaAccount(testMetaAccount())
        val signing = Submission(state = Submission.State.SIGNING, signingOwner = "signer", attempt = 1)
        val order = attempt(owner).copy(created = readyOrder(), submission = signing)
        assertTrue(dao.insertIfAbsent(order))

        dao.updateSubmissionState(owner, order.orderAttemptId, Submission.State.CANCELLED)
        assertEquals(Submission.State.CANCELLED, dao.find(owner, order.orderAttemptId)?.submission?.state)
        assertTrue(runCatching { dao.recordSignedHash(owner, order.orderAttemptId, "late-hash") }.isFailure)

        val retry = signing.copy(attempt = 2)
        dao.update(order.copy(submission = retry))
        dao.recordSignedHash(owner, order.orderAttemptId, "original")
        val broadcasting = retry.copy(state = Submission.State.BROADCASTING, transactionHash = "original")
        assertTrue(runCatching { dao.recordSignedHash(owner, order.orderAttemptId, "replacement") }.isFailure)
        dao.updateSubmissionState(owner, order.orderAttemptId, Submission.State.CANCELLED)
        assertEquals(broadcasting, dao.find(owner, order.orderAttemptId)?.submission)

        val previousHash = retry.copy(transactionHash = "existing")
        dao.update(order.copy(submission = previousHash))
        assertTrue(runCatching { dao.recordSignedHash(owner, order.orderAttemptId, "replacement") }.isFailure)
        dao.updateSubmissionState(owner, order.orderAttemptId, Submission.State.CANCELLED)
        assertEquals(previousHash, dao.find(owner, order.orderAttemptId)?.submission)
    }

    @Test
    fun writesAreScopedToTheWalletAndReview() = runBlocking {
        val owner = db.metaAccountDao().insertMetaAccount(testMetaAccount())
        val otherOwner = db.metaAccountDao().insertMetaAccount(testMetaAccount())
        val signing = Submission(Submission.State.SIGNING, "signer", 2)
        val order = attempt(owner).copy(created = readyOrder(), reviewedDeposit = reviewedDeposit(), submission = signing)
        val otherWalletOrder = order.copy(metaId = otherOwner, created = readyOrder().copy(orderId = "other-wallet"))
        val otherReviewOrder = order.copy(orderAttemptId = "other-review", created = readyOrder().copy(orderId = "other-review"))

        for (storedOrder in listOf(order, otherWalletOrder, otherReviewOrder)) {
            assertTrue(dao.insertIfAbsent(storedOrder))
        }
        val updatedOrder = order.copy(payAmount = "5")
        dao.update(updatedOrder)
        assertEquals(updatedOrder, dao.find(owner, order.orderAttemptId))

        dao.recordSignedHash(owner, order.orderAttemptId, "signed-hash")
        val broadcasting = signing.copy(state = Submission.State.BROADCASTING, transactionHash = "signed-hash")
        assertEquals(updatedOrder.copy(submission = broadcasting), dao.find(owner, order.orderAttemptId))
        dao.updateSubmissionState(owner, order.orderAttemptId, Submission.State.SUBMITTED)
        assertEquals(updatedOrder.copy(submission = broadcasting.copy(state = Submission.State.SUBMITTED)), dao.find(owner, order.orderAttemptId))
        assertEquals(otherReviewOrder, dao.find(owner, otherReviewOrder.orderAttemptId))
        assertEquals(otherWalletOrder, dao.find(otherOwner, order.orderAttemptId))

        db.metaAccountDao().deleteByIds(listOf(owner))
        val failure = runCatching { dao.update(updatedOrder) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        val hashFailure = runCatching { dao.recordSignedHash(owner, order.orderAttemptId, "another-hash") }.exceptionOrNull()
        assertTrue(hashFailure is IllegalStateException)
        assertNull(dao.find(owner, order.orderAttemptId))
        assertNull(dao.find(owner, otherReviewOrder.orderAttemptId))
        assertEquals(otherWalletOrder, dao.find(otherOwner, order.orderAttemptId))
    }

    @Test
    fun historyIncludesCreatedOrdersBeforeSigningAndStaysScopedToItsWallet() = runBlocking {
        val owner = db.metaAccountDao().insertMetaAccount(testMetaAccount())
        val otherOwner = db.metaAccountDao().insertMetaAccount(testMetaAccount())
        val old = attempt(owner).copy(created = readyOrder(), createdAt = 10)
        val blocked = attempt(owner).copy(
            orderAttemptId = "blocked",
            created = ExchangerAOrderLocal.Created("blocked-id", null, BlockReason.INVALID_DEPOSIT_ADDRESS),
            createdAt = 20,
        )
        val pending = attempt(owner).copy(orderAttemptId = "pending")
        val otherWallet = old.copy(metaId = otherOwner, created = readyOrder().copy(orderId = "other-wallet"), createdAt = 30)
        for (order in listOf(old, blocked, pending, otherWallet)) assertTrue(dao.insertIfAbsent(order))

        val history = dao.observeHistory(owner).first()
        assertEquals(listOf(blocked, old), history.map { it.order })
        assertTrue(history.all { it.order.submission == null })

        db.close()
        open()
        assertEquals(listOf(blocked, old), dao.observeHistory(owner).first().map { it.order })
        db.metaAccountDao().deleteByIds(listOf(owner))
        assertTrue(dao.observeHistory(owner).first().isEmpty())
        assertEquals(listOf(otherWallet), dao.observeHistory(otherOwner).first().map { it.order })
    }

    @Test
    fun historyPreservesVersion77OrdersAndUsesKnownLegacyTimes() = runBlocking {
        db.close()
        val owner = 1L
        migrationHelper.createDatabase(name, 77).use { oldDb ->
            oldDb.execSQL(
                """INSERT INTO meta_accounts(id, name, isSelected, position, type, globallyUniqueId)
                   VALUES (?, 'Wallet', 1, 0, 'SECRETS', 'wallet-id')""",
                arrayOf(owner)
            )
            for (review in listOf("known", "unknown")) {
                oldDb.execSQL(
                    """INSERT INTO exchanger_a_orders(metaId, reviewId, payChainId, payAssetId, receiveChainId, receiveAssetId,
                       payAmount, estimatedReceiveAmount, payoutAddress, refundAddress, created_orderId, created_blockReason)
                       VALUES (?, ?, 'asset-hub', 1, 'bittensor', 0, '1.5', '0.012', 'recipient', 'refund', ?, 'INCOMPLETE_RESPONSE')""",
                    arrayOf(owner, review, review)
                )
            }
            oldDb.execSQL(
                """INSERT INTO exchanger_a_order_statuses(orderId, state, depositClosed, createdAt)
                   VALUES ('known', 'completed', 1, 100)"""
            )
        }

        open()
        val history = dao.observeHistory(owner).first()
        assertEquals(listOf("known", "unknown"), history.map { it.order.orderAttemptId })
        assertTrue(history.all { it.order.createdAt == null })
        assertEquals(100L, history.first().status?.createdAt)
        assertNull(history.last().status)
        assertEquals(State.COMPLETED, history.first().status?.state)
    }

    private suspend fun openWithVersion76Wallet(): Long {
        db.close()
        val owner = 1L
        migrationHelper.createDatabase(name, 76).use { oldDb ->
            oldDb.execSQL(
                """INSERT INTO meta_accounts(id, name, isSelected, position, type, globallyUniqueId)
                   VALUES (?, 'Wallet', 1, 0, 'SECRETS', 'wallet-id')""",
                arrayOf(owner)
            )
        }

        open()
        assertEquals("Wallet", db.metaAccountDao().getMetaAccount(owner)?.name)
        return owner
    }

    private fun readyOrder() = ExchangerAOrderLocal.Created(
        orderId = "provider-id",
        deposit = ExchangerAOrderLocal.Deposit(10, "deposit-address"),
        amounts = ExchangerAOrderLocal.Amounts("1.5", "0.012"),
    )

    private fun reviewedDeposit() = ReviewedDeposit(
        specifiedSide = SpecifiedSide.PAY,
        requestedAmount = "1500000".toBigInteger(),
        amountLimit = "10000000".toBigInteger(),
        feeAssetId = 0,
        feeAmount = "500".toBigInteger(),
        confirmedAt = 123456789L,
        signingAddress = "proxy",
    )

    private fun attempt(metaId: Long) = ExchangerAOrderLocal(
        metaId = metaId,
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
    )
}
