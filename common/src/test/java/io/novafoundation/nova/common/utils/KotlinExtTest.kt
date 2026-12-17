package io.novafoundation.nova.common.utils

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertSame
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinExtTest {

    @Test
    fun `runCatchingCancellable preserves values and ordinary failures`() = runBlocking {
        val failure = IOException()
        val result = runCatchingCancellable {
            yield()
            "loaded"
        }

        assertEquals("loaded", result.getOrThrow())
        assertSame(failure, runCatchingCancellable { throw failure }.exceptionOrNull())
    }

    @Test
    fun `runCatchingCancellable propagates cancellation even in an active job`() = runBlocking {
        val cancellation = CancellationException("Stopped")

        val result = runCatching { runCatchingCancellable { throw cancellation } }

        assertSame(cancellation, result.exceptionOrNull())
    }

    @Test
    fun `cancelled transport cannot trigger failure recovery`() = runBlocking {
        var recovered = false

        val result = runCatching {
            coroutineScope {
                runCatchingCancellable {
                    cancel()
                    throw IOException()
                }.onFailure { recovered = true }
            }
        }

        assertTrue(result.exceptionOrNull() is CancellationException)
        assertFalse(recovered)
    }

    @Test
    fun `runCatchingCancellable does not swallow errors`() = runBlocking {
        val failure = AssertionError()

        val result = runCatching { runCatchingCancellable { throw failure } }

        assertSame(failure, result.exceptionOrNull())
    }

    @Test
    fun `integerDigits counts integer part regardless of sign scale or exponent`() {
        val cases = mapOf(
            "123.45" to 3,
            "123.4500" to 3,
            "-123.45" to 3,
            "1000" to 4,
            "1E+3" to 4,
            "0.001" to 1,
            "-0.001" to 1,
            "0" to 1,
            "0.000" to 1,
            "0E+3" to 1
        )

        for ((value, expected) in cases) {
            val amount = value.toBigDecimal()
            assertEquals(value, expected, amount.integerDigits)
            assertEquals("stripped $value", expected, amount.stripTrailingZeros().integerDigits)
        }
    }

    @Test
    fun `endsWith should return false for suffix bigger than content`() {
        assertFalse(byteArrayOf(0, 1).endsWith(byteArrayOf(0, 1, 2)))
    }

    @Test
    fun `endsWith should return true for suffix equal to the content`() {
        assertTrue(byteArrayOf(0, 1, 2).endsWith(byteArrayOf(0, 1, 2)))
    }

    @Test
    fun `endsWith should return true for correct suffix`() {
        assertTrue(byteArrayOf(0, 1, 2).endsWith(byteArrayOf(1, 2)))
    }

    @Test
    fun `endsWith should return true for incorrect suffix`() {
        assertFalse(byteArrayOf(0, 1, 2, 3).endsWith(byteArrayOf(1, 2)))
        assertFalse(byteArrayOf(0, 1, 2, 3).endsWith(byteArrayOf(2)))
    }
}
