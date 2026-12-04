package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.common.di.scope.FeatureScope
import io.novafoundation.nova.common.utils.formatting.toStripTrailingZerosString
import io.novafoundation.nova.core_db.dao.ExchangerAOrderDao
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.ReviewedDeposit
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.SpecifiedSide
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.Submission
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAAmountConstraints
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapOrder
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptKey
import io.novafoundation.nova.feature_wallet_api.domain.model.decimalAmount
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@FeatureScope
class ExchangerAOrderRepository @Inject constructor(
    private val source: ExchangerASource,
    private val orderDao: ExchangerAOrderDao,
    private val amountConstraints: ExchangerAAmountConstraints,
) {

    fun observe(key: OrderAttemptKey): Flow<ExternalSwapOrder?> =
        orderDao.observe(key.metaAccountId, key.attemptId.value).map { it?.toDomain() }

    /** Reserves the exact reviewed request and rejects reuse with different amounts or addresses. */
    @Throws(IllegalStateException::class)
    suspend fun reserveAttempt(
        key: OrderAttemptKey,
        quote: SwapQuote,
        refundAddress: String,
        payoutAddress: String,
    ): ExternalSwapOrder {
        val attempt = ExchangerAOrderLocal(
            metaId = key.metaAccountId,
            reviewId = key.attemptId.value,
            payChainId = quote.assetIn.chainId,
            payAssetId = quote.assetIn.id,
            receiveChainId = quote.assetOut.chainId,
            receiveAssetId = quote.assetOut.id,
            payAmount = formatExchangerARequestAmount(quote.amountIn, amountConstraints),
            estimatedReceiveAmount = quote.amountOut.decimalAmount.toStripTrailingZerosString(),
            refundAddress = refundAddress,
            payoutAddress = payoutAddress,
        )
        if (orderDao.insertIfAbsent(attempt)) return ExternalSwapOrder.CreationPending

        val existing = requireAttempt(key)
        if (existing.created != null) {
            check(existing.copy(created = null, reviewedDeposit = null, submission = null) == attempt) {
                "The existing order belongs to different reviewed amounts or addresses"
            }
            return existing.toDomain()
        }
        if (existing != attempt) orderDao.update(attempt)
        return ExternalSwapOrder.CreationPending
    }

    @Throws(IllegalStateException::class)
    suspend fun saveCreatedOrder(key: OrderAttemptKey, order: ExternalSwapOrder.Created) {
        val attempt = requireAttempt(key)
        orderDao.update(attempt.copy(created = order.toLocal(), submission = null))
    }

    suspend fun deletePendingAttempt(key: OrderAttemptKey) = orderDao.deletePendingAttempt(key.metaAccountId, key.attemptId.value)

    @Throws(IllegalStateException::class)
    suspend fun createOrder(key: OrderAttemptKey, payChain: Chain): ExternalSwapOrder.Created {
        val attempt = requireAttempt(key)
        return try {
            val response = source.createOrder(attempt.toRequest())
            response.mapToCreatedOrder(attempt, payChain)
        } catch (incomplete: ExchangerAIncompleteOrder) {
            ExternalSwapOrder.Blocked(incomplete.orderId, ExternalSwapOrder.BlockReason.INCOMPLETE_RESPONSE)
        }
    }

    @Throws(IOException::class, IllegalStateException::class)
    suspend fun orderStatus(key: OrderAttemptKey, payAsset: Chain.Asset): ExternalSwapOrder.Created {
        val attempt = requireAttempt(key)
        val response = source.orderStatus(requireNotNull(attempt.created).orderId)
        return response.mapToCreatedOrder(attempt, payAsset)
    }

    @Throws(IllegalStateException::class)
    suspend fun markSigning(
        key: OrderAttemptKey,
        signingOwner: String,
        quote: SwapQuote,
        reviewedLimit: SwapLimit,
        fee: SubmissionFee,
    ) {
        val attempt = requireAttempt(key)
        val (side, amountLimit) = when (reviewedLimit) {
            is SwapLimit.SpecifiedIn -> SpecifiedSide.PAY to reviewedLimit.amountOutMin
            is SwapLimit.SpecifiedOut -> SpecifiedSide.RECEIVE to reviewedLimit.amountInMax
        }
        val reviewed = ReviewedDeposit(
            specifiedSide = side,
            requestedAmount = quote.requestedAmount,
            amountLimit = amountLimit,
            feeAssetId = fee.asset.id,
            feeAmount = fee.amount,
            confirmedAt = System.currentTimeMillis(),
        )
        val signing = Submission(Submission.State.SIGNING, signingOwner, (attempt.submission?.attempt ?: 0) + 1)
        orderDao.update(attempt.copy(reviewedDeposit = reviewed, submission = signing))
    }

    @Throws(IllegalStateException::class)
    suspend fun recordSignedHash(key: OrderAttemptKey, signedHash: String) =
        orderDao.recordSignedHash(key.metaAccountId, key.attemptId.value, signedHash)

    @Throws(IllegalStateException::class)
    suspend fun markSubmitted(key: OrderAttemptKey) =
        orderDao.updateSubmissionState(key.metaAccountId, key.attemptId.value, Submission.State.SUBMITTED)

    @Throws(IllegalStateException::class)
    suspend fun cancelSigning(key: OrderAttemptKey) =
        orderDao.updateSubmissionState(key.metaAccountId, key.attemptId.value, Submission.State.CANCELLED)

    @Throws(IllegalStateException::class)
    private suspend fun requireAttempt(key: OrderAttemptKey): ExchangerAOrderLocal =
        checkNotNull(orderDao.find(key.metaAccountId, key.attemptId.value)) { "External swap attempt no longer exists" }

    private fun ExchangerAOrderLocal.toRequest() = ExchangerAOrderRequest(
        from = ExchangerAAssetReference(payChainId, payAssetId),
        to = ExchangerAAssetReference(receiveChainId, receiveAssetId),
        payAmount = payAmount,
        payoutAddress = payoutAddress,
        refundAddress = refundAddress,
    )
}
