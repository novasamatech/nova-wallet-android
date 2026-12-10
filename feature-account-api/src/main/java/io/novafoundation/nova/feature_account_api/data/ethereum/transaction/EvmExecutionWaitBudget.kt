package io.novafoundation.nova.feature_account_api.data.ethereum.transaction

import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

val Chain.evmExpectedBlockTime: Duration
    get() = additional?.defaultBlockTimeMillis?.takeIf { it > 0 }?.milliseconds ?: 12.seconds

val Chain.evmExecutionWaitBudget: Duration
    get() = maxOf(60.seconds, evmExpectedBlockTime * 10)
