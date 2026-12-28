package io.novafoundation.nova.feature_swap_core_api.data.paths.model

import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import java.math.BigInteger
import kotlin.time.Duration

class QuotedEdge<E>(
    val quotedAmount: BigInteger,
    val quote: BigInteger,
    val edge: E,
    val executionTime: ClosedRange<Duration>? = null,
    val simulation: ChangeNowSimulation = ChangeNowSimulation.DISABLED,
    val providerWarning: String? = null,
)
