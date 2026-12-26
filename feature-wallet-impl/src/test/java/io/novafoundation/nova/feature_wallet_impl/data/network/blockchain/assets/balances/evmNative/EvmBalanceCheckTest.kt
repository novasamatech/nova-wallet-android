package io.novafoundation.nova.feature_wallet_impl.data.network.blockchain.assets.balances.evmNative

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

class EvmBalanceCheckTest {

    @Test
    fun `coalesces rapid blocks and preserves every candidate hash for history`() = runTest {
        val heads = flow {
            repeat(300) {
                emit(it.toString())
                emit(it.toString())
                delay(200)
            }
        }

        val checks = heads.balanceCheckBlocks().toList()

        assertTrue(checks.size <= 11)
        assertEquals((0 until 300).map(Int::toString), checks.flatten())
    }

    @Test
    fun `slow chains check every new block without extra polls`() = runTest {
        val checks = flow {
            emit("a")
            delay(12.seconds)
            emit("b")
        }.balanceCheckBlocks().toList()

        assertEquals(listOf(setOf("a"), setOf("b")), checks)
    }
}
