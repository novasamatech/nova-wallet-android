package io.novafoundation.nova.feature_gift_impl.domain

import io.novafoundation.nova.common.validation.ValidationStatus

sealed interface GiftSubmission<out T> {

    class Completed<T>(val value: T) : GiftSubmission<T>

    class ReviewRequired(val failure: ValidationStatus.NotValid<Reason>) : GiftSubmission<Nothing>

    enum class Reason { FEE_CHANGED, BALANCE_CHANGED }
}
