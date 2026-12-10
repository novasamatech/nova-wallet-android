package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.execution.ExtrinsicDispatch
import io.novafoundation.nova.feature_account_api.data.extrinsic.execution.ExtrinsicExecutionResult
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionCorrection
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionObserver
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_impl.data.repository.SwapExecutionRepository
import javax.inject.Inject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

class SwapExecutionJournalFactory @Inject constructor(private val executionRepository: SwapExecutionRepository) {

    fun create(swapId: String, metaAccountId: Long): SwapExecutionObserver = object : SwapExecutionObserver {

        @Throws(IllegalStateException::class)
        override suspend fun start(segmentIndex: Int, segment: SwapFee.SwapSegment, limit: SwapLimit): SwapExecutionObserver.Segment {
            val sessionId = executionRepository.start(swapId, metaAccountId, segmentIndex, segment, limit)
            return SegmentJournal(
                swapId = swapId,
                sessionId = sessionId,
                segment = segment,
                limit = limit,
                executionRepository = executionRepository,
            )
        }
    }

    private class SegmentJournal(
        private val swapId: String,
        private val sessionId: String,
        private val segment: SwapFee.SwapSegment,
        private val limit: SwapLimit,
        private val executionRepository: SwapExecutionRepository,
    ) : SwapExecutionObserver.Segment {

        private var state: SwapStepExecution.State = SwapStepExecution.State.Signing

        private var submission: ExtrinsicSubmission? = null

        @Throws(IllegalStateException::class)
        override suspend fun beforeBroadcast(submission: ExtrinsicSubmission) {
            withContext(NonCancellable) {
                executionRepository.recordSubmission(swapId, sessionId, segment, limit, submission)
                this@SegmentJournal.submission = submission
                state = SwapStepExecution.State.SubmissionUnknown
            }
        }

        @Throws(IllegalStateException::class)
        override suspend fun executed(result: ExtrinsicExecutionResult) {
            val outcome = when (result.outcome) {
                is ExtrinsicDispatch.Ok -> when (checkNotNull(submission).callExecutionType) {
                    CallExecutionType.IMMEDIATE -> SwapStepExecution.State.OriginExecuted
                    CallExecutionType.DELAYED -> SwapStepExecution.State.AwaitingExecution
                }
                is ExtrinsicDispatch.Failed -> SwapStepExecution.State.Failed
                ExtrinsicDispatch.Unknown -> SwapStepExecution.State.SubmissionUnknown
            }
            executionRepository.record(swapId, sessionId, outcome, hash = result.extrinsicHash, blockHash = result.blockHash)
            state = outcome
        }

        @Throws(IllegalStateException::class)
        override suspend fun completed(correction: SwapExecutionCorrection) {
            check(checkNotNull(submission).callExecutionType == CallExecutionType.IMMEDIATE)
            val completed = SwapStepExecution.State.Completed(correction.actualReceivedAmount)
            executionRepository.record(swapId, sessionId, completed)
            state = completed
        }

        @Throws(IllegalStateException::class)
        override suspend fun interrupted() {
            if (state == SwapStepExecution.State.Signing) {
                withContext(NonCancellable) {
                    executionRepository.record(swapId, sessionId, SwapStepExecution.State.NotSubmitted)
                }
                state = SwapStepExecution.State.NotSubmitted
            }
        }
    }
}
