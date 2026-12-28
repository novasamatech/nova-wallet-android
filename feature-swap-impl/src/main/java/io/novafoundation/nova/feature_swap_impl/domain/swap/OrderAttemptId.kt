package io.novafoundation.nova.feature_swap_impl.domain.swap

import java.util.UUID

@JvmInline
value class OrderAttemptId private constructor(val value: String) {

    companion object {

        fun create(): OrderAttemptId = OrderAttemptId(UUID.randomUUID().toString())

        fun fromString(value: String): OrderAttemptId = OrderAttemptId(value)
    }
}
