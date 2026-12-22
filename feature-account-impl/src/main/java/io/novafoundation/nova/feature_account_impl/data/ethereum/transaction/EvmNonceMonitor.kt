package io.novafoundation.nova.feature_account_impl.data.ethereum.transaction

import java.math.BigInteger
import kotlin.time.Duration

// A single advancing nonce on a lagging RPC endpoint is insufficient evidence of replacement.
private const val MIN_CONSUMED_NONCE_CHECKS = 4

internal class EvmNonceMonitor(private val transactionNonce: BigInteger, private val droppedWindow: Duration) {

    private var firstConsumedCheck: Duration? = null

    private var consumedChecks = 0

    fun recordConfirmedNonce(latestNonce: BigInteger, elapsed: Duration): Boolean {
        if (latestNonce <= transactionNonce) {
            firstConsumedCheck = null
            consumedChecks = 0
            return false
        }

        val firstCheck = firstConsumedCheck ?: elapsed
        firstConsumedCheck = firstCheck
        consumedChecks++

        return consumedChecks >= MIN_CONSUMED_NONCE_CHECKS && elapsed - firstCheck >= droppedWindow
    }
}
