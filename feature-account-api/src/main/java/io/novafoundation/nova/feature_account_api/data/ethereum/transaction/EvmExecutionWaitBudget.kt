package io.novafoundation.nova.feature_account_api.data.ethereum.transaction

import kotlin.time.Duration.Companion.hours
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// Keep the observation policy in sync with iOS EvmTransactionMonitorTiming.
// defaultBlockTime is configured per chain in milliseconds. Missing entries use Ethereum's slot time.
private val FALLBACK_BLOCK_TIME = 12.seconds

private val MINIMUM_INCLUSION_WAIT = 60.seconds

private const val INCLUSION_WAIT_BLOCKS = 10

private const val REPLACEMENT_WINDOW_BLOCKS = 3

private val MINIMUM_REPLACEMENT_WINDOW = 30.seconds

class EvmWatchTiming internal constructor(blockTime: Duration) {

    val waitBudget = maxOf(MINIMUM_INCLUSION_WAIT, blockTime * INCLUSION_WAIT_BLOCKS)

    val droppedWindow = maxOf(MINIMUM_REPLACEMENT_WINDOW, blockTime * REPLACEMENT_WINDOW_BLOCKS)

    private val pollInterval = blockTime.coerceIn(1.seconds, 4.seconds)

    private val slowPollBase = blockTime.coerceIn(1.seconds, 12.seconds)

    fun pollIntervalForAge(age: Duration): Duration = when {
        age < waitBudget -> pollInterval
        age < 1.hours -> slowPollBase * 3
        else -> slowPollBase * 10
    }
}

val Chain.evmWatchTiming: EvmWatchTiming
    get() {
        val blockTime = additional?.defaultBlockTimeMillis?.takeIf { it > 0 }?.milliseconds ?: FALLBACK_BLOCK_TIME
        return EvmWatchTiming(blockTime)
    }
