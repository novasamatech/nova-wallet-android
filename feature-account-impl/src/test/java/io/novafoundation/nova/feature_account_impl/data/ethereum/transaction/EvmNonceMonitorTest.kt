package io.novafoundation.nova.feature_account_impl.data.ethereum.transaction

import io.novafoundation.nova.runtime.ethereum.EvmRpcException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

class EvmNonceMonitorTest {

    @Test
    fun `requires four consumed checks and a full observation window`() {
        val monitor = EvmNonceMonitor(4.toBigInteger(), droppedWindow = 36.seconds)
        val consumed = 5.toBigInteger()

        assertFalse(monitor.recordConfirmedNonce(consumed, 2.seconds))
        assertFalse(monitor.recordConfirmedNonce(consumed, 10.seconds))
        assertFalse(monitor.recordConfirmedNonce(consumed, 38.seconds))
        assertTrue(monitor.recordConfirmedNonce(consumed, 42.seconds))
    }

    @Test
    fun `restarts the observation window when the nonce is unconsumed`() {
        val monitor = EvmNonceMonitor(4.toBigInteger(), droppedWindow = 36.seconds)
        val consumed = 5.toBigInteger()

        assertFalse(monitor.recordConfirmedNonce(consumed, 2.seconds))
        assertFalse(monitor.recordConfirmedNonce(consumed, 20.seconds))
        assertFalse(monitor.recordConfirmedNonce(4.toBigInteger(), 30.seconds))
        assertFalse(monitor.recordConfirmedNonce(consumed, 38.seconds))
        assertFalse(monitor.recordConfirmedNonce(consumed, 42.seconds))
        assertFalse(monitor.recordConfirmedNonce(consumed, 60.seconds))
        assertTrue(monitor.recordConfirmedNonce(consumed, 74.seconds))
    }

    @Test
    fun `does not treat possibly accepted submissions as definitive rejections`() {
        val uncertainMessages = listOf(
            "already known",
            "nonce too low",
            "REPLACEMENT_TRANSACTION_UNDERPRICED",
            "gas price too low to replace",
            "node temporarily unavailable"
        )

        uncertainMessages.forEach { message ->
            assertFalse(message, EvmRpcException(-32000, message).isDefinitiveSendRejection())
        }

        assertTrue(EvmRpcException(-32000, "max fee per gas less than block base fee").isDefinitiveSendRejection())
        assertTrue(EvmRpcException(-32000, "insufficient funds for gas * price + value").isDefinitiveSendRejection())
        assertTrue(EvmRpcException(-32000, "INVALID_SENDER").isDefinitiveSendRejection())
    }
}
