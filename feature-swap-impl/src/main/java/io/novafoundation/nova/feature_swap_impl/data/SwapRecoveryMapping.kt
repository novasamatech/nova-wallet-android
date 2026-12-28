package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.core_db.model.SwapStepExecutionLocal
import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapRecoveryStep
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainTransferTracking
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novasama.substrate_sdk_android.extensions.fromHex

fun mapSwapRecoveryStepFromLocal(step: SwapStepLocal): SwapRecoveryStep? {
    val execution = step.execution ?: return null
    val first = step.route.first().assetIn
    val last = step.route.last().assetOut
    val callExecutionType = when (execution.executionType) {
        SwapStepExecutionLocal.ExecutionType.IMMEDIATE -> CallExecutionType.IMMEDIATE
        SwapStepExecutionLocal.ExecutionType.DELAYED -> CallExecutionType.DELAYED
        null -> null
    }
    val destinationChainId = execution.destinationChainId
    val nextDestinationBlock = execution.nextDestinationBlock
    val tracking = if (destinationChainId != null && nextDestinationBlock != null) {
        CrossChainTransferTracking(
            destinationChainId = destinationChainId,
            nextBlock = nextDestinationBlock.toBigInteger(),
            messageId = execution.messageId,
        )
    } else {
        null
    }
    return SwapRecoveryStep(
        sessionId = execution.sessionId,
        assetIn = FullChainAssetId(chainId = first.chainId, assetId = first.assetId),
        assetOut = FullChainAssetId(chainId = last.chainId, assetId = last.assetId),
        execution = mapSwapStepExecutionFromLocal(execution),
        amountInPlanks = execution.amountInPlanks.toBigInteger(),
        callExecutionType = callExecutionType,
        executingAccount = execution.executingAccount?.fromHex(),
        crossChainTracking = tracking,
    )
}
