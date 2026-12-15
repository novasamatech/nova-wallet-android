package io.novafoundation.nova.core_db.dao

import io.novafoundation.nova.core_db.converters.SwapConverters
import com.google.gson.Gson

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.novafoundation.nova.common.utils.mapAsync
import io.novafoundation.nova.core_db.AppDatabase
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal
import io.novafoundation.nova.core_db.model.SwapExchangerAOrderLinkLocal
import io.novafoundation.nova.core_db.model.SwapLocal
import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.core_db.model.SwapRouteEdgeLocal
import io.novafoundation.nova.core_db.model.SwapExchangeTypeLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.core_db.model.SwapStepExecutionLocal
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SwapDaoTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private val name = "swaps-" + UUID.randomUUID()

    private lateinit var db: AppDatabase

    @Before
    fun open() {
        val gson = Gson()
        val swapConverters = SwapConverters(gson)
        db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addTypeConverter(swapConverters)
            .build()
    }

    @After
    fun close() {
        db.close()
        context.deleteDatabase(name)
    }

    @Test
    fun swapExistsBeforeOrderAndSurvivesReopening() = runBlocking {
        val owner = db.metaAccountDao().insertMetaAccount(testMetaAccount())
        val swap = swap(owner)
        val steps = listOf(step())
        listOf(1, 2).mapAsync { db.swapDao().saveSwap(swap, steps) }
        db.close()
        open()

        val history = db.swapDao().observeHistory(owner).first().single()
        assertEquals(swap, history.swap)
        assertEquals(steps, history.steps)
        assertTrue(history.orderLinks.isEmpty())
        assertNull(db.swapDao().observeSwap(owner + 1, swap.id).first())

        db.metaAccountDao().deleteByIds(listOf(owner))
        assertEquals(0, count("swaps"))
        assertEquals(0, count("swap_steps"))
    }

    @Test
    fun orderLinkIsIdempotentAndCannotMoveBetweenSwaps() = runBlocking {
        val owner = db.metaAccountDao().insertMetaAccount(testMetaAccount())
        db.swapDao().saveSwap(swap(owner), listOf(step()))
        db.exchangerAOrderDao().insertIfAbsent(order(owner))
        val link = SwapExchangerAOrderLinkLocal(owner, "review", "swap", "0")
        listOf(1, 2).mapAsync { db.swapDao().linkOrder(link) }
        assertEquals(1, count("swap_exchanger_a_order_links"))

        db.swapDao().saveSwap(swap(owner).copy(id = "other"), listOf(step().copy(swapId = "other")))
        val result = runCatching { db.swapDao().linkOrder(link.copy(swapId = "other")) }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertEquals(link, db.swapDao().findOrderLink(owner, "review"))
    }

    @Test
    fun failedLinkRollsBackOrderCreation() = runBlocking {
        val owner = db.metaAccountDao().insertMetaAccount(testMetaAccount())
        db.swapDao().saveSwap(swap(owner), listOf(step()))
        val result = runCatching {
            db.exchangerAOrderDao().runInTransaction {
                db.exchangerAOrderDao().insertIfAbsent(order(owner))
                db.swapDao().linkOrder(SwapExchangerAOrderLinkLocal(owner, "review", "swap", "missing"))
            }
        }
        assertTrue(result.isFailure)
        assertNull(db.exchangerAOrderDao().find(owner, "review"))
        assertEquals(1, count("swaps"))
    }

    @Test
    fun crossWalletOrderAndSwapIdentityAreRejected() = runBlocking {
        val owner = db.metaAccountDao().insertMetaAccount(testMetaAccount())
        val other = db.metaAccountDao().insertMetaAccount(testMetaAccount())
        db.swapDao().saveSwap(swap(owner), listOf(step()))
        db.exchangerAOrderDao().insertIfAbsent(order(other))

        assertTrue(runCatching { db.swapDao().linkOrder(SwapExchangerAOrderLinkLocal(other, "review", "swap", "0")) }.isFailure)
        assertTrue(runCatching { db.swapDao().saveSwap(swap(other), listOf(step())) }.isFailure)
        assertEquals(owner, db.swapDao().findSwap("swap")?.swap?.metaId)
    }

    @Test
    fun executionIsStoredInStepAndStaleUpdatesAreRejected() = runBlocking {
        val owner = db.metaAccountDao().insertMetaAccount(testMetaAccount())
        val step = step().copy(type = SwapStepLocal.Type.ON_CHAIN)
        db.swapDao().saveSwap(swap(owner), listOf(step))
        val outcomes = listOf("first", "second").mapAsync { sessionId ->
            runCatching { db.swapDao().updateExecution(step, step.copy(execution = execution(sessionId))) }
        }
        assertEquals(1, outcomes.count { it.isSuccess })
        assertEquals(1, count("swap_steps"))
        val signing = db.swapDao().findSwap("swap")!!.steps.single()
        val cancelled = signing.copy(execution = signing.execution!!.copy(state = SwapStepExecutionLocal.State.NOT_SUBMITTED))
        db.swapDao().updateExecution(signing, cancelled)
        val restarted = cancelled.copy(execution = execution("restarted"))
        db.swapDao().updateExecution(cancelled, restarted)
        assertTrue(runCatching { db.swapDao().updateExecution(signing, cancelled) }.isFailure)
        assertNull(db.swapDao().findStepBySession("swap", signing.execution!!.sessionId))

        // Re-confirming the same plan must preserve its execution.
        db.swapDao().saveSwap(swap(owner), listOf(step))
        db.close()
        open()
        assertEquals(restarted, db.swapDao().findStepBySession("swap", "restarted"))
        assertEquals(1, count("swap_steps"))
        db.metaAccountDao().deleteByIds(listOf(owner))
        assertEquals(0, count("swap_steps"))
    }

    @Test
    fun multipleOrderAttemptsRemainLinkedToOneStep() = runBlocking {
        val owner = db.metaAccountDao().insertMetaAccount(testMetaAccount())
        db.swapDao().saveSwap(swap(owner), listOf(step()))
        listOf("first", "second").forEach { id ->
            db.exchangerAOrderDao().insertIfAbsent(order(owner).copy(orderAttemptId = id))
            db.swapDao().linkOrder(
                link = SwapExchangerAOrderLinkLocal(metaId = owner, orderAttemptId = id, swapId = "swap", stepId = "0"),
                expectedPreviousAttemptId = if (id == "second") "first" else null,
            )
        }
        val stale = runCatching {
            db.exchangerAOrderDao().runInTransaction {
                db.exchangerAOrderDao().insertIfAbsent(order(owner).copy(orderAttemptId = "stale"))
                db.swapDao().linkOrder(
                    link = SwapExchangerAOrderLinkLocal(metaId = owner, orderAttemptId = "stale", swapId = "swap", stepId = "0"),
                    expectedPreviousAttemptId = "first",
                )
            }
        }
        assertTrue(stale.exceptionOrNull() is IllegalStateException)
        val saved = db.swapDao().findSwap("swap")!!
        assertEquals(2, count("exchanger_a_orders"))
        assertEquals(listOf(0, 1), saved.orderLinks.map { it.attemptIndex }.sorted())
        assertEquals(setOf("0"), saved.orderLinks.map { it.stepId }.toSet())
    }

    private fun swap(owner: Long) = SwapLocal(
        metaId = owner,
        id = "swap",
        amountIn = "1.5",
        estimatedAmountOut = "0.012",
        createdAt = 1,
        requestedAmount = "1.5",
        specifiedIn = true,
        slippage = 0.01,
        confirmedFees = emptyList(),
    )

    private fun step() = SwapStepLocal(
        swapId = "swap",
        id = "0",
        position = 0,
        type = SwapStepLocal.Type.EXCHANGER_A,
        route = listOf(
            SwapRouteEdgeLocal(
                exchangeType = SwapExchangeTypeLocal.EXCHANGER_A,
                assetIn = AssetAndChainId(chainId = "hub", assetId = 1),
                assetOut = AssetAndChainId(chainId = "tao", assetId = 0),
                poolId = null,
            )
        ),
    )

    private fun execution(sessionId: String) = SwapStepExecutionLocal(
        sessionId = sessionId,
        confirmedFees = emptyList(),
        chainId = "hub",
        createdAt = 1,
        state = SwapStepExecutionLocal.State.SIGNING,
        amountInPlanks = "100",
        estimatedAmountOutPlanks = "200",
        limitInPlanks = "190",
        specifiedIn = true,
        signedHash = null,
        blockHash = null,
        receivedAmountInPlanks = null,
        executingAccount = null,
        signingAccount = null,
        executionType = null,
    )

    private fun count(table: String): Int = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM " + table).use {
        it.moveToFirst()
        it.getInt(0)
    }

    private fun order(owner: Long) = ExchangerAOrderLocal(
        metaId = owner,
        orderAttemptId = "review",
        payChainId = "hub",
        payAssetId = 1,
        receiveChainId = "tao",
        receiveAssetId = 0,
        payAmount = "1.5",
        estimatedReceiveAmount = "0.012",
        payoutAddress = "payout",
        refundAddress = "refund",
    )
}
