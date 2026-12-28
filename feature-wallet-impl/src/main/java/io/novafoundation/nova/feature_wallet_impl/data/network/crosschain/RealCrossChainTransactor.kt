package io.novafoundation.nova.feature_wallet_impl.data.network.crosschain

import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.runtime.network.rpc.RpcCalls
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainDeliveryFailedException
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainTransferTracking
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainTransferArrival
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.sentXcmMessageId
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.XcmMessageResult
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.processedXcmEvents
import kotlinx.coroutines.delay
import java.math.BigInteger
import io.novasama.substrate_sdk_android.hash.isPositive
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.TransactionOrigin
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmissionCallbacks
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicService
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.execution.ExtrinsicExecutionResult
import io.novafoundation.nova.feature_account_api.data.extrinsic.execution.requireOk
import io.novafoundation.nova.feature_account_api.data.model.Fee
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.events.tryDetectDeposit
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransferBase
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.CrossChainTransactor
import io.novafoundation.nova.feature_wallet_api.domain.model.xcm.CrossChainTransferConfiguration
import io.novafoundation.nova.feature_wallet_api.domain.model.xcm.destinationChainId
import io.novafoundation.nova.feature_wallet_api.domain.model.xcm.dynamic.DynamicCrossChainTransferFeatures
import io.novafoundation.nova.feature_wallet_api.domain.model.xcm.dynamic.reserve.remoteReserveLocation
import io.novafoundation.nova.feature_wallet_api.domain.model.xcm.originChainId
import io.novafoundation.nova.feature_wallet_impl.data.network.crosschain.dynamic.DynamicCrossChainTransactor
import io.novafoundation.nova.feature_wallet_impl.data.network.crosschain.legacy.LegacyCrossChainTransactor
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.runtime.multiNetwork.findRelayChainOrThrow
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.EventsRepository
import io.novafoundation.nova.runtime.repository.ChainStateRepository
import io.novafoundation.nova.runtime.repository.expectedBlockTime
import io.novasama.substrate_sdk_android.runtime.extrinsic.builder.ExtrinsicBuilder
import java.io.IOException
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

class RealCrossChainTransactor(
    private val assetSourceRegistry: AssetSourceRegistry,
    private val eventsRepository: EventsRepository,
    private val chainStateRepository: ChainStateRepository,
    private val chainRegistry: ChainRegistry,
    private val dynamic: DynamicCrossChainTransactor,
    private val legacy: LegacyCrossChainTransactor,
    private val rpcCalls: RpcCalls,
) : CrossChainTransactor {

    context(ExtrinsicService)
    override suspend fun estimateOriginFee(
        configuration: CrossChainTransferConfiguration,
        transfer: AssetTransferBase
    ): Fee {
        return estimateFee(
            chain = transfer.originChain,
            origin = transfer.metaAccountId?.let(TransactionOrigin::WalletWithId) ?: TransactionOrigin.SelectedWallet,
            submissionOptions = ExtrinsicService.SubmissionOptions(
                feePaymentCurrency = transfer.feePaymentCurrency
            )
        ) {
            crossChainTransfer(configuration, transfer, crossChainFee = Balance.ZERO)
        }
    }

    context(ExtrinsicService)
    override suspend fun performTransfer(
        configuration: CrossChainTransferConfiguration,
        transfer: AssetTransferBase,
        crossChainFee: Balance,
        submissionCallbacks: ExtrinsicSubmissionCallbacks?,
    ): Result<ExtrinsicSubmission> {
        return submitExtrinsic(
            chain = transfer.originChain,
            submissionCallbacks = submissionCallbacks,
            origin = transfer.metaAccountId?.let(TransactionOrigin::WalletWithId) ?: TransactionOrigin.SelectedWallet,
            submissionOptions = ExtrinsicService.SubmissionOptions(
                feePaymentCurrency = transfer.feePaymentCurrency
            )
        ) {
            crossChainTransfer(configuration, transfer, crossChainFee)
        }
    }

    override suspend fun requiredRemainingAmountAfterTransfer(configuration: CrossChainTransferConfiguration): Balance {
        return when (configuration) {
            is CrossChainTransferConfiguration.Dynamic -> dynamic.requiredRemainingAmountAfterTransfer(configuration.config)
            is CrossChainTransferConfiguration.Legacy -> legacy.requiredRemainingAmountAfterTransfer(configuration.config)
        }
    }

    context(ExtrinsicService)
    override suspend fun performAndTrackTransfer(
        configuration: CrossChainTransferConfiguration,
        transfer: AssetTransferBase,
        onOriginExecuted: suspend (ExtrinsicExecutionResult) -> Unit,
        submissionCallbacks: ExtrinsicSubmissionCallbacks?,
        onTracking: suspend (CrossChainTransferTracking) -> Unit,
    ): Result<Balance> = runCatchingCancellable {
        val destination = transfer.destinationChain.id
        val head = rpcCalls.getFinalizedHead(destination)
        var tracking = CrossChainTransferTracking(
            destinationChainId = destination,
            nextBlock = rpcCalls.getBlockHeader(destination, head).number.toBigInteger() + BigInteger.ONE,
            messageId = null,
        )
        onTracking(tracking)
        val receipt = performTransferAwaitingOrigin(configuration, transfer, submissionCallbacks).getOrThrow()
        onOriginExecuted(receipt)
        receipt.requireOk()
        val events = (receipt.outcome as io.novafoundation.nova.feature_account_api.data.extrinsic.execution.ExtrinsicDispatch.Ok).emittedEvents
        tracking = tracking.copy(messageId = checkNotNull(sentXcmMessageId(events)) { "The transfer has no unique XCM message ID" })
        onTracking(tracking)
        val received = withTimeoutOrNull(60.seconds) {
            var arrival: CrossChainTransferArrival? = null
            while (arrival == null) {
                arrival = findArrival(transfer, tracking) { updated ->
                    onTracking(updated)
                    tracking = updated
                }
                if (arrival == null) delay(3.seconds)
            }
            onTracking(tracking.copy(arrival = arrival))
            when (arrival) {
                is CrossChainTransferArrival.Received -> arrival.amount
                is CrossChainTransferArrival.Failed -> throw CrossChainDeliveryFailedException()
            }
        }
        received ?: throw IOException("The XCM destination has not confirmed receipt yet")
    }

    @Throws(IllegalArgumentException::class, IllegalStateException::class, IOException::class)
    override suspend fun findArrival(
        transfer: AssetTransferBase,
        tracking: CrossChainTransferTracking,
        onTracking: suspend (CrossChainTransferTracking) -> Unit,
    ): CrossChainTransferArrival? {
        require(tracking.destinationChainId == transfer.destinationChain.id)
        val messageId = tracking.messageId ?: return null
        val chainId = tracking.destinationChainId
        val finalizedHash = rpcCalls.getFinalizedHead(chainId)
        val finalizedNumber = rpcCalls.getBlockHeader(chainId, finalizedHash).number.toBigInteger()
        // Each refresh is bounded. Persisting the cursor makes later refreshes continue the same search.
        val lastBlock = minOf(finalizedNumber, tracking.nextBlock + BigInteger.valueOf(63))
        var blockNumber = tracking.nextBlock
        while (blockNumber <= lastBlock) {
            val hash = rpcCalls.getBlockHash(chainId, blockNumber)
            val block = eventsRepository.getBlockEvents(chainId, hash)
            val groups = listOf(block.initialization) + block.applyExtrinsic.map { it.events } + listOf(block.finalization)
            val detector = assetSourceRegistry.getEventDetector(transfer.destinationChainAsset)
            for (events in groups) {
                val messageEvents = when (val result = processedXcmEvents(events, messageId)) {
                    null -> continue
                    XcmMessageResult.Failed -> return CrossChainTransferArrival.Failed(blockHash = hash)
                    is XcmMessageResult.Success -> result.events
                }
                val deposits = messageEvents.mapNotNull { detector.tryDetectDeposit(it) }
                    .filter { it.destination == transfer.recipientAccountId }
                check(deposits.size <= 1) { "The message contains ambiguous deposits for the beneficiary" }
                val deposit = deposits.singleOrNull()
                if (deposit != null) {
                    check(deposit.amount.isPositive() && deposit.amount <= transfer.amountPlanks) { "Unexpected destination transfer amount" }
                    return CrossChainTransferArrival.Received(amount = deposit.amount, blockHash = hash)
                }
            }
            blockNumber += BigInteger.ONE
            onTracking(tracking.copy(nextBlock = blockNumber))
        }
        return null
    }

    override suspend fun supportsXcmExecute(
        originChainId: ChainId,
        features: DynamicCrossChainTransferFeatures
    ): Boolean {
        return dynamic.supportsXcmExecute(originChainId, features)
    }

    override suspend fun estimateMaximumExecutionTime(configuration: CrossChainTransferConfiguration): Duration {
        val originChainId = configuration.originChainId
        val remoteReserveChainId = configuration.transferType.remoteReserveLocation()?.chainId
        val destinationChainId = configuration.destinationChainId

        val relayId = chainRegistry.findRelayChainOrThrow(originChainId)

        var totalDuration = ZERO

        if (remoteReserveChainId != null) {
            totalDuration += maxTimeToTransmitMessage(originChainId, remoteReserveChainId, relayId)
            totalDuration += maxTimeToTransmitMessage(remoteReserveChainId, destinationChainId, relayId)
        } else {
            totalDuration += maxTimeToTransmitMessage(originChainId, destinationChainId, relayId)
        }

        return totalDuration
    }

    private suspend fun maxTimeToTransmitMessage(from: ChainId, to: ChainId, relay: ChainId): Duration {
        val toProduceBlockOnOrigin = chainStateRepository.expectedBlockTime(from)
        val toProduceBlockOnDestination = chainStateRepository.expectedBlockTime(to)
        val toProduceBlockOnRelay = if (from != relay && to != relay) chainStateRepository.expectedBlockTime(relay) else ZERO

        return toProduceBlockOnOrigin + toProduceBlockOnRelay + toProduceBlockOnDestination
    }

    context(ExtrinsicService)
    override suspend fun performTransferAwaitingOrigin(
        configuration: CrossChainTransferConfiguration,
        transfer: AssetTransferBase,
        submissionCallbacks: ExtrinsicSubmissionCallbacks?,
    ): Result<ExtrinsicExecutionResult> {
        return submitExtrinsicAndAwaitExecution(
            chain = transfer.originChain,
            submissionCallbacks = submissionCallbacks,
            origin = transfer.metaAccountId?.let(TransactionOrigin::WalletWithId) ?: TransactionOrigin.SelectedWallet,
            submissionOptions = ExtrinsicService.SubmissionOptions(
                feePaymentCurrency = transfer.feePaymentCurrency
            )
        ) {
            // We are transferring the exact amount, so we should add nothing on top of the transfer amount
            crossChainTransfer(configuration, transfer, crossChainFee = Balance.ZERO)
        }
    }

    private suspend fun ExtrinsicBuilder.crossChainTransfer(
        configuration: CrossChainTransferConfiguration,
        transfer: AssetTransferBase,
        crossChainFee: Balance
    ) {
        when (configuration) {
            is CrossChainTransferConfiguration.Dynamic -> dynamic.crossChainTransfer(configuration.config, transfer, crossChainFee)
            is CrossChainTransferConfiguration.Legacy -> legacy.crossChainTransfer(configuration.config, transfer, crossChainFee)
        }
    }
}
