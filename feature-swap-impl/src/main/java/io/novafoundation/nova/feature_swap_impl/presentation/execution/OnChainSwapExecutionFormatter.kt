package io.novafoundation.nova.feature_swap_impl.presentation.execution

import io.novafoundation.nova.common.data.network.runtime.binding.DispatchError
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.formatting.format
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationDisplayData
import io.novafoundation.nova.feature_swap_api.domain.model.SwapOperationSubmissionException
import io.novafoundation.nova.feature_swap_api.domain.model.SwapProgressStep
import io.novafoundation.nova.feature_swap_api.domain.model.remainingTimeWhenExecuting
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapExecutionProgress
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapState
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState.Status
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapProgressModel
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainDeliveryFailedException
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.formatToken
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.asset
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.runtime.multiNetwork.chainWithAsset
import javax.inject.Inject

internal class OnChainSwapExecutionFormatter @Inject constructor(
    private val resourceManager: ResourceManager,
    private val chainRegistry: ChainRegistry,
    private val tokenFormatter: TokenFormatter,
) {

    fun completedSteps(record: SwapHistoryRecord, chains: Map<ChainId, Chain>): List<SwapProgressModel.Step> {
        return record.completedOnChainSteps.map { step ->
            val received = step.receivedAmount
            val asset = step.assetOut.chainAsset
            val network = chains[step.assetOut.id.chainId]?.name ?: step.assetOut.id.chainId
            val label = if (asset != null && received != null) {
                val amount = tokenFormatter.formatToken(received, asset.symbol)
                resourceManager.getString(R.string.swap_remaining_credit, amount, network)
            } else {
                network
            }
            SwapProgressModel.Step(label = label, status = SwapProgressModel.StepStatus.COMPLETED, hasTransaction = false)
        }
    }

    suspend fun inProgress(step: SwapProgressStep, state: SwapState): SwapProgressModel.InProgress {
        val operationsLabel = resourceManager.getString(R.string.swap_execution_operations_progress, step.index + 1, state.fee.segments.size)
        return SwapProgressModel.InProgress(
            stepDescription = step.displayData.formatStep(),
            remainingTime = state.quote.executionEstimate?.remainingTimeWhenExecuting(step.index),
            operationsLabel = operationsLabel
        )
    }

    suspend fun outcome(state: SwapState, checkpoint: SwapExecutionSavedState): SwapProgressModel {
        val at = resourceManager.formatDateTime(checkpoint.at)
        val segments = state.fee.segments
        return when (checkpoint.status) {
            Status.COMPLETED -> SwapProgressModel.Completed(
                at = at,
                operationsLabel = resourceManager.getQuantityString(R.plurals.swap_execution_operations_completed, segments.size, segments.size)
            )
            Status.NEW, Status.RUNNING -> SwapProgressModel.Interrupted(
                reason = resourceManager.getString(R.string.swap_execution_interrupted),
                at = at,
                steps = stepModels(state, checkpoint, unknown = true)
            )
            Status.FAILED, Status.DELIVERY_FAILED -> SwapProgressModel.Failed(
                reason = checkpoint.reason ?: genericFailureMessage(checkpoint.stepIndex, state),
                at = at,
                steps = stepModels(state, checkpoint, unknown = false),
                canRetry = checkpoint.status == Status.FAILED
            )
        }
    }

    suspend fun failureMessage(update: SwapExecutionProgress.TransactionFailed): String {
        val message = failureLabel(update.step.index, update.step.displayData)
        val detail = when (val error = update.failure.error) {
            is SwapOperationSubmissionException.SimulationFailed -> resourceManager.getString(R.string.swap_dry_run_failed_inline_message)
            is CrossChainDeliveryFailedException -> resourceManager.getString(R.string.swap_history_delivery_failed)
            is DispatchError.Module -> error.toString()
            else -> null
        }
        return if (detail == null) message else "$message: $detail"
    }

    private suspend fun genericFailureMessage(index: Int, state: SwapState): String {
        val segment = state.fee.segments[index]
        return failureLabel(index, segment.operation.constructDisplayData(segment.netFlow))
    }

    private suspend fun failureLabel(index: Int, display: AtomicOperationDisplayData): String {
        return resourceManager.getString(R.string.swap_execution_failure, (index + 1).format(), display.formatStep(forFailureMessage = true))
    }

    private suspend fun stepModels(state: SwapState, checkpoint: SwapExecutionSavedState, unknown: Boolean): List<SwapProgressModel.Step> {
        return state.fee.segments.mapIndexed { index, segment ->
            SwapProgressModel.Step(
                label = segment.operation.constructDisplayData(segment.netFlow).formatStep(),
                status = when {
                    index < checkpoint.stepIndex -> SwapProgressModel.StepStatus.COMPLETED
                    index > checkpoint.stepIndex -> SwapProgressModel.StepStatus.PENDING
                    unknown -> SwapProgressModel.StepStatus.UNKNOWN
                    else -> SwapProgressModel.StepStatus.FAILED
                },
                hasTransaction = index == checkpoint.stepIndex && checkpoint.transactionHash != null
            )
        }
    }

    private suspend fun AtomicOperationDisplayData.formatStep(forFailureMessage: Boolean = false): String {
        return when (this) {
            is AtomicOperationDisplayData.Swap -> {
                val (chain, fromAsset) = chainRegistry.chainWithAsset(from.chainAssetId)
                val toAsset = chainRegistry.asset(to.chainAssetId)

                val label = if (forFailureMessage) R.string.swap_execution_failure_swap_label else R.string.swap_execution_progress_swap_label
                resourceManager.getString(
                    label,
                    tokenFormatter.formatToken(from.amount, fromAsset),
                    tokenFormatter.formatToken(to.amount, toAsset),
                    chain.name
                )
            }

            is AtomicOperationDisplayData.Transfer -> {
                val destination = chainRegistry.getChain(to.chainId)
                formatTransferStep(from, amount, destination.name, forFailureMessage)
            }

            is AtomicOperationDisplayData.Exchange -> formatTransferStep(from.chainAssetId, from.amount, providerName, forFailureMessage)
        }
    }

    private suspend fun formatTransferStep(from: FullChainAssetId, amount: Balance, destination: String, forFailureMessage: Boolean): String {
        val (chain, asset) = chainRegistry.chainWithAsset(from)
        val formattedAmount = tokenFormatter.formatToken(amount, asset)
        return if (forFailureMessage) {
            resourceManager.getString(R.string.swap_execution_failure_transfer_label, formattedAmount, chain.name, destination)
        } else {
            resourceManager.getString(R.string.swap_execution_progress_transfer_label, formattedAmount, destination)
        }
    }
}
