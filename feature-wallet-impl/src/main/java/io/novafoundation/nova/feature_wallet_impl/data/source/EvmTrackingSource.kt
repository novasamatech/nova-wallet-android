package io.novafoundation.nova.feature_wallet_impl.data.source

import android.util.Log
import io.novafoundation.nova.common.di.scope.FeatureScope
import io.novafoundation.nova.common.utils.LOG_TAG
import io.novafoundation.nova.core_db.dao.OperationDao
import io.novafoundation.nova.core_db.model.operation.EvmTransferTrackingLocal
import io.novafoundation.nova.core_db.model.operation.EvmTransferTrackingLocal.Purpose
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal
import io.novafoundation.nova.core_db.model.operation.OperationLocal
import io.novafoundation.nova.core_db.model.operation.TransferOperationJoin
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmissionCallbacks
import io.novafoundation.nova.feature_account_api.domain.model.requireAddressIn
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.domain.TransferPurpose
import io.novafoundation.nova.feature_wallet_api.domain.model.PendingEvmSubmission
import io.novafoundation.nova.feature_wallet_impl.data.mappers.createAppOperation
import io.novafoundation.nova.runtime.ext.isEnabled
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import java.math.BigInteger
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

internal class TrackedEvmTransfer(
    val chainId: ChainId,
    val hash: String,
    val sender: String,
    val nonce: BigInteger?,
    val submittedAt: Long,
    val recheckStaleNonce: Boolean,
    val signedBytes: String?
)

@FeatureScope
class EvmTrackingSource @Inject constructor(
    private val operations: OperationDao,
    private val chainRegistry: ChainRegistry
) {

    internal suspend fun reserve(
        submission: ExtrinsicSubmission.Evm,
        transfer: WeightedAssetTransfer,
        purpose: TransferPurpose,
        submissionCallbacks: ExtrinsicSubmissionCallbacks? = null,
        signedBytes: String? = null,
    ): Boolean {
        require(submissionCallbacks == null || purpose == TransferPurpose.STANDARD)
        val chain = transfer.originChain
        val hash = submission.hash.lowercase()
        val tracking = EvmTransferTrackingLocal(
            chainId = chain.id,
            hash = hash,
            sender = transfer.sender.requireAddressIn(chain),
            nonce = submission.nonce,
            submittedAt = System.currentTimeMillis(),
            recipient = transfer.recipient.takeUnless { purpose == TransferPurpose.STANDARD },
            purpose = when (purpose) {
                TransferPurpose.STANDARD -> if (submissionCallbacks == null) Purpose.NORMAL else Purpose.SWAP_DEPOSIT
                TransferPurpose.GIFT_FUNDING -> Purpose.GIFT_FUNDING
                TransferPurpose.GIFT_SPEND -> Purpose.GIFT_SPEND
            },
            signedBytes = signedBytes
        )

        if (purpose == TransferPurpose.GIFT_SPEND) return operations.reserveEvmTransfer(tracking)

        // A failed draft must abort the reservation before handing signed bytes to any node.
        val draft = createAppOperation(
            hash = hash,
            transfer = transfer,
            fee = transfer.fee.submissionFee,
            trackEvm = true,
            submittedAt = tracking.submittedAt
        )
        if (submissionCallbacks == null) return operations.reserveEvmTransfer(tracking, draft)

        return operations.reserveEvmDeposit(
            tracking = tracking,
            draft = draft,
        ) {
            submissionCallbacks.onBeforeBroadcast(submission)
        }
    }

    internal suspend fun discardRejected(chainId: ChainId, hash: String): Boolean {
        return operations.discardRejectedEvmSubmission(chainId, hash.lowercase())
    }

    internal suspend fun resolvedOutcome(chainId: ChainId, hash: String): EvmTransferOutcome? {
        return operations.observeResolvedEvmSubmission(chainId, hash.lowercase()).first()?.outcome()
    }

    internal suspend fun resolvedNonce(chainId: ChainId, hash: String): BigInteger? {
        return operations.observeResolvedEvmSubmission(chainId, hash.lowercase()).first()?.nonce
    }

    internal fun observeGiftFunding(chainId: ChainId, recipient: String): Flow<EvmTransferOutcome?> {
        return operations.observeGiftFunding(chainId, recipient).map { it?.outcome() }.distinctUntilChanged()
    }

    internal fun observeSuccessfulGiftSpend(chainId: ChainId, sender: String): Flow<String?> {
        return operations.observeSuccessfulGiftSpend(chainId, sender).map { it?.recipient }.distinctUntilChanged()
    }

    internal suspend fun pendingGiftSpend(chainId: ChainId, sender: String): PendingEvmSubmission? {
        val pending = operations.pendingEvmSubmission(chainId, sender) ?: return null
        return PendingEvmSubmission(hash = pending.hash, recipient = pending.recipient)
    }

    internal suspend fun awaitOutcome(chainId: ChainId, hash: String): EvmTransferOutcome {
        val resolved = operations.observeResolvedEvmSubmission(chainId, hash.lowercase())
            .first { it != null || !chainRegistry.hasRegisteredEthereumApi(chainId) }
        return resolved?.outcome() ?: throw EvmSubmissionException.Pending(hash)
    }

    private fun EvmTransferTrackingLocal.outcome(): EvmTransferOutcome? = when {
        status == OperationBaseLocal.Status.PENDING -> null
        dropped -> EvmTransferOutcome.Dropped
        else -> EvmTransferOutcome.Included(
            successful = status == OperationBaseLocal.Status.COMPLETED,
            fee = fee,
            blockHash = blockHash,
            blockNumber = blockNumber
        )
    }

    internal fun pendingTransfers(): Flow<List<TrackedEvmTransfer>> = operations.observePendingEvmTransfers().map { transfers ->
        transfers.map { row ->
            TrackedEvmTransfer(
                chainId = row.chainId,
                hash = row.hash,
                sender = row.sender,
                nonce = row.nonce,
                submittedAt = row.submittedAt,
                recheckStaleNonce = when (row.purpose) {
                    Purpose.GIFT_SPEND, Purpose.SWAP_DEPOSIT -> row.nonce != null
                    Purpose.NORMAL, Purpose.GIFT_FUNDING -> false
                },
                signedBytes = row.signedBytes
            )
        }
    }

    internal suspend fun resolve(tracking: TrackedEvmTransfer, outcome: EvmTransferOutcome) {
        val included = outcome as? EvmTransferOutcome.Included
        val dropped = outcome == EvmTransferOutcome.Dropped
        operations.resolveEvmTransfer(
            chainId = tracking.chainId,
            hash = tracking.hash,
            status = if (included?.successful == true) OperationBaseLocal.Status.COMPLETED else OperationBaseLocal.Status.FAILED,
            fee = if (dropped) BigInteger.ZERO else included?.fee,
            blockHash = included?.blockHash,
            blockNumber = included?.blockNumber,
            dropped = dropped
        )
    }

    internal suspend fun adoptLegacyTransfers() {
        combine(
            operations.observeLegacyPendingTransfers(),
            chainRegistry.chainsById
        ) { legacy, chains -> legacy to chains }.collect { (legacy, chains) ->
            legacy.forEach { previous ->
                val chain = chains[previous.base.assetId.chainId] ?: return@forEach
                val type = chain.assetsById[previous.base.assetId.assetId]?.type
                if (!chain.isEnabled || !chain.isEthereumBased) return@forEach
                if (type != Chain.Asset.Type.EvmNative && type !is Chain.Asset.Type.EvmErc20) return@forEach
                try {
                    adoptLegacyTransfer(previous, chain)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w(LOG_TAG, "Could not adopt pending EVM operation", failure)
                }
            }
        }
    }

    private suspend fun adoptLegacyTransfer(previous: TransferOperationJoin, chain: Chain) {
        val hash = previous.base.hash?.lowercase() ?: return
        val tracking = EvmTransferTrackingLocal(
            chainId = chain.id,
            hash = hash,
            sender = previous.transfer.sender,
            nonce = null,
            submittedAt = previous.base.time
        )
        val operation = OperationLocal.manualTransfer(
            hash = tracking.hash,
            address = previous.base.address,
            chainId = tracking.chainId,
            chainAssetId = previous.base.assetId.assetId,
            amount = previous.transfer.amount,
            senderAddress = tracking.sender,
            receiverAddress = previous.transfer.receiver,
            fee = previous.transfer.fee,
            status = OperationBaseLocal.Status.PENDING,
            source = OperationBaseLocal.Source.APP,
            operationId = "evm:${tracking.hash}",
            submittedAt = tracking.submittedAt
        )
        operations.adoptLegacyEvmTransfer(previous, operation, tracking)
    }
}
