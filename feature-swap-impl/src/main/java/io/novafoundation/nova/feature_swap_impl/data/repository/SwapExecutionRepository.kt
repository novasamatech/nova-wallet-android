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
import io.novafoundation.nova.feature_swap_impl.data.mapSwapRecoveryStepFromLocal
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapRecoveryStep
import io.novafoundation.nova.feature_swap_impl.data.SwapSource
import io.novafoundation.nova.feature_swap_impl.data.mapSwapStepExecutionStateToLocal
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepExecution
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainTransferArrival
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainTransferTracking
import java.math.BigInteger
import io.novafoundation.nova.common.di.scope.FeatureScope
import java.util.concurrent.ConcurrentHashMap
import java.util.UUID
import javax.inject.Inject

@FeatureScope
class SwapExecutionRepository @Inject constructor(
    private val swapSource: SwapSource,
    private val transactionHistoryMapper: SwapTransactionHistoryMapper,
) {

    private val activeSessions = ConcurrentHashMap.newKeySet<String>()

    fun isActive(sessionId: String): Boolean = sessionId in activeSessions

    fun release(sessionId: String) {
        activeSessions.remove(sessionId)
    }

    @Throws(IllegalStateException::class)
    suspend fun recoverySteps(metaAccountId: Long, swapId: String): List<SwapRecoveryStep> {
        val saved = swapSource.findSwap(swapId) ?: return emptyList()
        check(saved.swap.metaId == metaAccountId)
        return saved.steps.filter { it.type == SwapStepLocal.Type.ON_CHAIN }.mapNotNull(::mapSwapRecoveryStepFromLocal)
    }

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
        activeSessions.add(sessionId)
        runCatching { swapSource.updateExecution(step, step.copy(execution = execution)) }
            .onFailure { activeSessions.remove(sessionId) }
            .getOrThrow()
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
    suspend fun recordCrossChainTracking(swapId: String, sessionId: String, tracking: CrossChainTransferTracking) {
        val step = checkNotNull(swapSource.findStepBySession(swapId, sessionId))
        val saved = checkNotNull(step.execution)
        check(step.route.last().assetOut.chainId == tracking.destinationChainId)
        check(saved.messageId == null || saved.messageId == tracking.messageId)
        if (saved.state.isTerminal) return
        val cursor = saved.nextDestinationBlock?.toBigInteger()
        if (cursor != null && tracking.nextBlock < cursor) return
        val deliveryFailed = tracking.arrival is CrossChainTransferArrival.Failed
        val updated = saved.copy(
            destinationChainId = tracking.destinationChainId,
            nextDestinationBlock = tracking.nextBlock.toString(),
            messageId = tracking.messageId,
            destinationBlockHash = tracking.arrival?.blockHash ?: saved.destinationBlockHash,
            state = if (deliveryFailed) SwapStepExecutionLocal.State.DELIVERY_FAILED else saved.state,
            actualSpentAmountInPlanks = if (deliveryFailed) saved.amountInPlanks else saved.actualSpentAmountInPlanks,
        )
        if (updated == saved) return
        swapSource.updateExecution(expected = step, updated = step.copy(execution = updated))
    }

    @Throws(IllegalStateException::class)
    suspend fun record(
        swapId: String,
        sessionId: String,
        state: SwapStepExecution.State,
        hash: String? = null,
        blockHash: String? = null,
        actualSpentAmountInPlanks: BigInteger? = null,
        destinationBlockHash: String? = null,
    ) {
        val step = checkNotNull(swapSource.findStepBySession(swapId, sessionId))
        val saved = checkNotNull(step.execution) { "Swap execution no longer exists" }
        check(hash == null || saved.signedHash == null || saved.signedHash.equals(hash, ignoreCase = true))
        check(state != SwapStepExecution.State.NotSubmitted || saved.signedHash == null) {
            "A signed execution cannot become safe to resubmit"
        }
        val localState = mapSwapStepExecutionStateToLocal(state)
        check(!saved.state.isTerminal || localState == saved.state) { "Terminal execution cannot regress" }
        val updated = saved.copy(
            state = localState,
            signedHash = hash ?: saved.signedHash,
            blockHash = blockHash ?: saved.blockHash,
            actualSpentAmountInPlanks = actualSpentAmountInPlanks?.toString() ?: saved.actualSpentAmountInPlanks,
            destinationBlockHash = destinationBlockHash ?: saved.destinationBlockHash,
            receivedAmountInPlanks = (state as? SwapStepExecution.State.Completed)?.receivedAmountInPlanks?.toString() ?: saved.receivedAmountInPlanks,
        )
        if (updated == saved) return
        swapSource.updateExecution(expected = step, updated = step.copy(execution = updated))
    }
}

private val SwapStepExecutionLocal.State.isTerminal: Boolean
    get() = when (this) {
        SwapStepExecutionLocal.State.COMPLETED, SwapStepExecutionLocal.State.FAILED, SwapStepExecutionLocal.State.DELIVERY_FAILED -> true
        SwapStepExecutionLocal.State.SIGNING, SwapStepExecutionLocal.State.NOT_SUBMITTED, SwapStepExecutionLocal.State.SUBMISSION_UNKNOWN,
        SwapStepExecutionLocal.State.AWAITING_EXECUTION, SwapStepExecutionLocal.State.ORIGIN_EXECUTED -> false
    }
