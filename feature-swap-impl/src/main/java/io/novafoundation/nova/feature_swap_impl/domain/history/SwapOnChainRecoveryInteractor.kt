package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.common.utils.atLeastZero
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentCurrency
import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.requireAddressIn
import io.novafoundation.nova.feature_swap_impl.data.SwapExecutionRecoverySource
import io.novafoundation.nova.feature_swap_impl.data.repository.SwapExecutionRepository
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransferBase
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainTransferArrival
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.CrossChainTransfersUseCase
import io.novafoundation.nova.runtime.ext.getAssetOrThrow
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import javax.inject.Inject

/** Restores known execution outcomes without starting another transaction. */
class SwapOnChainRecoveryInteractor @Inject constructor(
    private val executionRepository: SwapExecutionRepository,
    private val recoverySource: SwapExecutionRecoverySource,
    private val accountRepository: AccountRepository,
    private val crossChainTransfersUseCase: CrossChainTransfersUseCase,
    private val chainRegistry: ChainRegistry,
) {

    suspend fun reconcile(metaAccountId: Long, swapId: String): Result<Unit> = runCatchingCancellable {
        val steps = executionRepository.recoverySteps(metaAccountId = metaAccountId, swapId = swapId)
        for (step in steps) {
            if (executionRepository.isActive(step.sessionId)) continue
            val execution = step.execution
            if (execution.state == SwapStepExecution.State.Signing && execution.signedHash == null) {
                executionRepository.record(swapId = swapId, sessionId = step.sessionId, state = SwapStepExecution.State.NotSubmitted)
                continue
            }
            val unresolved = execution.state == SwapStepExecution.State.SubmissionUnknown || execution.state == SwapStepExecution.State.OriginExecuted
            if (!unresolved || execution.signedHash == null || step.callExecutionType != CallExecutionType.IMMEDIATE) continue
            when (val origin = recoverySource.findOrigin(step)) {
                SwapRecoveryOrigin.Unknown -> Unit
                is SwapRecoveryOrigin.Failed -> executionRepository.record(
                    swapId = swapId,
                    sessionId = step.sessionId,
                    state = SwapStepExecution.State.Failed,
                    hash = execution.signedHash,
                    blockHash = origin.blockHash,
                )
                is SwapRecoveryOrigin.Executed -> {
                    if (step.assetIn.chainId == step.assetOut.chainId) {
                        reconcileSwap(swapId = swapId, step = step, origin = origin)
                    } else {
                        reconcileCrossChain(metaAccountId = metaAccountId, swapId = swapId, step = step, origin = origin)
                    }
                }
            }
        }
    }

    private suspend fun reconcileSwap(swapId: String, step: SwapRecoveryStep, origin: SwapRecoveryOrigin.Executed) {
        val amounts = recoverySource.findSwapAmounts(step = step, blockHash = origin.blockHash) ?: return
        executionRepository.record(
            swapId = swapId,
            sessionId = step.sessionId,
            state = SwapStepExecution.State.Completed((amounts.received - amounts.transferredOut).atLeastZero()),
            blockHash = origin.blockHash,
            actualSpentAmountInPlanks = amounts.spent,
        )
    }

    private suspend fun reconcileCrossChain(metaAccountId: Long, swapId: String, step: SwapRecoveryStep, origin: SwapRecoveryOrigin.Executed) {
        val savedTracking = step.crossChainTracking ?: return
        val messageId = origin.messageId ?: return
        if (savedTracking.messageId != null && savedTracking.messageId != messageId) return
        val tracking = savedTracking.copy(messageId = messageId)
        val originChain = chainRegistry.getChain(step.assetIn.chainId)
        val destinationChain = chainRegistry.getChain(step.assetOut.chainId)
        val wallet = accountRepository.getMetaAccount(metaAccountId)
        val transfer = AssetTransferBase(
            recipient = wallet.requireAddressIn(destinationChain),
            originChain = originChain,
            originChainAsset = originChain.getAssetOrThrow(step.assetIn.assetId),
            destinationChain = destinationChain,
            destinationChainAsset = destinationChain.getAssetOrThrow(step.assetOut.assetId),
            feePaymentCurrency = FeePaymentCurrency.Native,
            amountPlanks = step.amountInPlanks,
            metaAccountId = metaAccountId,
        )
        executionRepository.recordCrossChainTracking(swapId = swapId, sessionId = step.sessionId, tracking = tracking)
        val arrival = crossChainTransfersUseCase.findTransferArrival(
            transfer = transfer,
            tracking = tracking,
        ) { checkpoint ->
            executionRepository.recordCrossChainTracking(swapId = swapId, sessionId = step.sessionId, tracking = checkpoint)
        } ?: return
        executionRepository.record(
            swapId = swapId,
            sessionId = step.sessionId,
            state = when (arrival) {
                is CrossChainTransferArrival.Received -> SwapStepExecution.State.Completed(arrival.amount)
                is CrossChainTransferArrival.Failed -> SwapStepExecution.State.DeliveryFailed
            },
            blockHash = origin.blockHash,
            actualSpentAmountInPlanks = step.amountInPlanks,
            destinationBlockHash = arrival.blockHash,
        )
    }
}
