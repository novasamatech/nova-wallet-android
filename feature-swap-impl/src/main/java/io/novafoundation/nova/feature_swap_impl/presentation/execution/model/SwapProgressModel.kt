package io.novafoundation.nova.feature_swap_impl.presentation.execution.model

import kotlin.time.Duration

sealed class SwapProgressModel {

    class InProgress(
        val stepIndex: Int,
        val stepDescription: String,
        val remainingTime: Duration?,
        val operationsLabel: String
    ) : SwapProgressModel()

    class Completed(val at: String, val operationsLabel: String) : SwapProgressModel()

    class Failed(
        val reason: String,
        val at: String,
        val steps: List<Step>,
        val canRetry: Boolean,
    ) : SwapProgressModel()

    class Interrupted(val reason: String, val at: String, val steps: List<Step>) : SwapProgressModel()

    data class Step(val label: String, val status: StepStatus, val hasTransaction: Boolean)

    enum class StepStatus { COMPLETED, FAILED, PENDING, UNKNOWN }
}
