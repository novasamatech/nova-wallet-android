package io.novafoundation.nova.feature_swap_impl.data.repository

import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novasama.substrate_sdk_android.extensions.toHexString
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.feature_swap_impl.data.mapSwapFeeToLocal
import io.novafoundation.nova.core_db.model.SwapStepExecutionLocal
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_impl.domain.history.historyFees
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_api.domain.model.estimatedAmountIn
import io.novafoundation.nova.feature_swap_api.domain.model.estimatedAmountOut
import io.novafoundation.nova.feature_swap_impl.data.SwapSource
import io.novafoundation.nova.feature_swap_impl.data.mapSwapStepExecutionStateToLocal
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution
import java.util.UUID
import javax.inject.Inject

class SwapExecutionRepository @Inject constructor(
    private val swapSource: SwapSource,
    private val transactionHistoryMapper: SwapTransactionHistoryMapper,
) {

    @Throws(IllegalStateException::class)
    suspend fun start(swapId: String, metaAccountId: Long, segmentIndex: Int, segment: SwapFee.SwapSegment, limit: SwapLimit): String {
        val saved = checkNotNull(swapSource.findSwap(swapId))
        check(saved.swap.metaId == metaAccountId)
        val step = checkNotNull(saved.steps.singleOrNull { it.position == segmentIndex })
        check(step.type == SwapStepLocal.Type.ON_CHAIN)
        val route = step.route
        check(FullChainAssetId(chainId = route.first().assetIn.chainId, assetId = route.first().assetIn.assetId) == segment.operation.assetIn)
        check(FullChainAssetId(chainId = route.last().assetOut.chainId, assetId = route.last().assetOut.assetId) == segment.operation.assetOut)
        val previous = step.execution
        val canStart = previous == null || previous.state == SwapStepExecutionLocal.State.NOT_SUBMITTED && previous.signedHash == null
        check(canStart) { "The step already has an unresolved or submitted transaction" }
        // A new signing session invalidates callbacks from the previous, unsubmitted session without retaining attempt history.
        val sessionId = UUID.randomUUID().toString()
        val boundary = when (limit) {
            is SwapLimit.SpecifiedIn -> limit.amountOutMin
            is SwapLimit.SpecifiedOut -> limit.amountInMax
        }
        val execution = SwapStepExecutionLocal(
            sessionId = sessionId,
            confirmedFees = segment.fee.historyFees(segmentIndex).map(::mapSwapFeeToLocal),
            chainId = route.first().assetIn.chainId,
            createdAt = System.currentTimeMillis(),
            state = SwapStepExecutionLocal.State.SIGNING,
            amountInPlanks = limit.estimatedAmountIn.toString(),
            estimatedAmountOutPlanks = limit.estimatedAmountOut.toString(),
            limitInPlanks = boundary.toString(),
            specifiedIn = limit is SwapLimit.SpecifiedIn,
            signedHash = null,
            blockHash = null,
            receivedAmountInPlanks = null,
            executingAccount = null,
            signingAccount = null,
            executionType = null,
        )
        swapSource.updateExecution(step, step.copy(execution = execution))
        return sessionId
    }

    @Throws(IllegalStateException::class)
    suspend fun recordSubmission(
        swapId: String,
        sessionId: String,
        segment: SwapFee.SwapSegment,
        limit: SwapLimit,
        submission: ExtrinsicSubmission,
    ) {
        val step = checkNotNull(swapSource.findStepBySession(swapId, sessionId))
        val saved = checkNotNull(step.execution)
        check(saved.state == SwapStepExecutionLocal.State.SIGNING && saved.signedHash == null)
        check(submission.hash.isNotBlank())
        val confirmedOrigin = segment.fee.submissionFee.submissionOrigin
        check(submission.submissionOrigin.executingAccount.contentEquals(confirmedOrigin.executingAccount))
        check(submission.submissionOrigin.signingAccount.contentEquals(confirmedOrigin.signingAccount))
        val swap = checkNotNull(swapSource.findSwap(swapId))
        val operations = transactionHistoryMapper.pendingOperations(swap.swap.metaId, segment, limit, submission)
        val executionType = when (submission.callExecutionType) {
            CallExecutionType.IMMEDIATE -> SwapStepExecutionLocal.ExecutionType.IMMEDIATE
            CallExecutionType.DELAYED -> SwapStepExecutionLocal.ExecutionType.DELAYED
        }
        swapSource.saveSubmission(
            expected = step,
            updated = step.copy(
                execution = saved.copy(
                    state = SwapStepExecutionLocal.State.SUBMISSION_UNKNOWN,
                    signedHash = submission.hash,
                    executingAccount = submission.submissionOrigin.executingAccount.toHexString(),
                    signingAccount = submission.submissionOrigin.signingAccount.toHexString(),
                    executionType = executionType,
                )
            ),
            operations = operations,
        )
    }

    @Throws(IllegalStateException::class)
    suspend fun record(
        swapId: String,
        sessionId: String,
        state: SwapStepExecution.State,
        hash: String? = null,
        blockHash: String? = null,
    ) {
        val step = checkNotNull(swapSource.findStepBySession(swapId, sessionId))
        val saved = checkNotNull(step.execution) { "Swap execution no longer exists" }
        check(hash == null || saved.signedHash == null || saved.signedHash.equals(hash, ignoreCase = true))
        check(state != SwapStepExecution.State.NotSubmitted || saved.signedHash == null) {
            "A signed execution cannot become safe to resubmit"
        }
        swapSource.updateExecution(
            expected = step,
            updated = step.copy(
                execution = saved.copy(
                    state = mapSwapStepExecutionStateToLocal(state),
                    signedHash = hash ?: saved.signedHash,
                    blockHash = blockHash ?: saved.blockHash,
                    receivedAmountInPlanks = (state as? SwapStepExecution.State.Completed)?.receivedAmountInPlanks?.toString() ?: saved.receivedAmountInPlanks,
                )
            )
        )
    }
}
