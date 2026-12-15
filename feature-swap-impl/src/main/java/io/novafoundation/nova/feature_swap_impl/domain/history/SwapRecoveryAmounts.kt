package io.novafoundation.nova.feature_swap_impl.domain.history

import java.math.BigInteger

class SwapRecoveryAmounts(
    val spent: BigInteger,
    val received: BigInteger,
    val transferredOut: BigInteger,
)
