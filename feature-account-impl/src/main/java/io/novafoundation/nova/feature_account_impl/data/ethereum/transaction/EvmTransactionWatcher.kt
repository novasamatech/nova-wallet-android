package io.novafoundation.nova.feature_account_impl.data.ethereum.transaction

import android.util.Log
import io.novafoundation.nova.common.utils.LOG_TAG
import io.novafoundation.nova.runtime.ext.usesOpStackFees
import io.novafoundation.nova.core.ethereum.OpStackReceipt
import io.novafoundation.nova.core.ethereum.Web3Api
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.evmWatchTiming
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmWatchTiming
import io.novafoundation.nova.runtime.ethereum.EvmRpcException
import io.novafoundation.nova.runtime.ethereum.requireRpcResult
import io.novafoundation.nova.runtime.ethereum.sendSuspend
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.getCallEthereumApi
import io.novafoundation.nova.runtime.multiNetwork.getSubscriptionEthereumApi
import java.math.BigInteger
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.methods.response.TransactionReceipt
import org.web3j.utils.Numeric
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private val HEAD_CHECK_SPACING = 2.seconds

private val TRANSFER_WATCH_LIMIT = 24.hours

internal class EvmTransactionWatcher(
    private val chainRegistry: ChainRegistry,
    private val timeSource: TimeSource
) {

    @Inject
    constructor(chainRegistry: ChainRegistry) : this(chainRegistry, TimeSource.Monotonic)

    suspend fun trackTransfer(
        chain: Chain,
        hash: String,
        senderAddress: String,
        nonce: BigInteger?,
        age: Duration,
        recheckStaleNonce: Boolean = false
    ): EvmTransferOutcome? {
        val stale = age >= TRANSFER_WATCH_LIMIT
        if (stale && (!recheckStaleNonce || nonce == null)) {
            val receipt = readRpc { chainRegistry.getCallEthereumApi(chain.id)?.unverifiedReceipt(chain, hash) }?.getOrNull()
            // A malformed receipt is not an empty answer, so it must not lead to a check for absence
            if (receipt != null) return receipt.toIncludedOutcomeOrNull(hash) ?: keepPending(chain, "the regular receipt is malformed")

            return if (nonce == null) checkFirstNode(chain, hash) else null
        }

        val startedAt = timeSource.markNow()
        val timing = chain.evmWatchTiming
        val nonceMonitor = nonce?.let { EvmNonceMonitor(it, timing.droppedWindow) }

        val remainingWatch = if (stale) timing.waitBudget else TRANSFER_WATCH_LIMIT - age
        val pollingAge = if (stale) Duration.ZERO else age
        var lastCheck = -HEAD_CHECK_SPACING

        return try {
            withTimeoutOrNull(remainingWatch) {
                checkTriggers(chain, timing, timing.waitBudget - age, pollingAge, startedAt)
                    .map { trigger ->
                        val elapsed = startedAt.elapsedNow()
                        if (trigger == Trigger.HEAD && elapsed - lastCheck < HEAD_CHECK_SPACING) return@map null
                        lastCheck = elapsed

                        val api = readRpc { chainRegistry.getCallEthereumApi(chain.id) }?.getOrNull()
                        api?.let { checkReceipt(it, chain, hash, senderAddress, nonceMonitor, startedAt.elapsedNow()) }
                    }
                    .first { it != null }
                    ?.toIncludedOutcome()
            }
        } catch (_: EvmSubmissionException.Dropped) {
            EvmTransferOutcome.Dropped
        }
    }

    /**
     * Without a nonce nothing on chain can prove that the transfer was dropped.
     * Only the first node of the chain config is trusted to say that the transaction does not exist.
     */
    private suspend fun checkFirstNode(chain: Chain, hash: String): EvmTransferOutcome? {
        val api = readRpc { chainRegistry.getFirstNodeEthereumApi(chain.id) }?.getOrNull()
            ?: return keepPending(chain, "the first node is not available")

        val receiptRead = readRpc { api.unverifiedReceipt(chain, hash) }
        if (receiptRead == null || receiptRead.isFailure) return keepPending(chain, "the receipt request failed, ${receiptRead.failureCause()}")

        val receipt = receiptRead.getOrNull()
        if (receipt != null) return receipt.toIncludedOutcomeOrNull(hash) ?: keepPending(chain, "the receipt is malformed")

        val transactionRead = readRpc { api.ethGetTransactionByHash(hash).sendSuspend().requireRpcResult().result }
        if (transactionRead == null || transactionRead.isFailure) return keepPending(chain, "the transaction request failed, ${transactionRead.failureCause()}")
        if (transactionRead.getOrNull() != null) return keepPending(chain, "the transaction has no receipt yet")

        Log.w(LOG_TAG, "Old EVM transfer on ${chain.id} is dropped: the first node does not know the transaction")
        return EvmTransferOutcome.Dropped
    }

    private fun keepPending(chain: Chain, reason: String): EvmTransferOutcome? {
        Log.w(LOG_TAG, "Old EVM transfer on ${chain.id} stays pending: $reason")
        return null
    }

    // The error message is left out: it comes from the node and may contain the url or the hash
    private fun Result<*>?.failureCause(): String {
        if (this == null) return "timeout"
        val failure = exceptionOrNull()

        return if (failure is EvmRpcException) "RPC error ${failure.type}" else "${failure?.javaClass?.simpleName}"
    }

    private suspend fun checkReceipt(
        api: Web3Api,
        chain: Chain,
        hash: String,
        senderAddress: String,
        nonceMonitor: EvmNonceMonitor?,
        elapsed: Duration
    ): TransactionReceipt? {
        val receiptRead = readRpc { api.receipt(chain, hash) } ?: return null
        if (receiptRead.isFailure) return null

        receiptRead.getOrNull()?.let { return it }
        if (nonceMonitor == null) return null

        val latestNonce = readRpc {
            api.ethGetTransactionCount(senderAddress, DefaultBlockParameterName.LATEST).sendSuspend().requireRpcResult().transactionCount
        }?.getOrNull() ?: return null

        if (!nonceMonitor.recordConfirmedNonce(latestNonce, elapsed)) return null

        val verification = readRpc { api.receipt(chain, hash) } ?: return null
        if (verification.isFailure) return null

        return verification.getOrNull() ?: throw EvmSubmissionException.Dropped(hash)
    }

    private suspend fun Web3Api.receipt(chain: Chain, hash: String): TransactionReceipt? {
        return unverifiedReceipt(chain, hash)?.requireValid(hash)
    }

    private suspend fun Web3Api.unverifiedReceipt(chain: Chain, hash: String): TransactionReceipt? {
        return if (chain.usesOpStackFees) {
            opStackReceipt(hash).sendSuspend().requireRpcResult().result
        } else {
            ethGetTransactionReceipt(hash).sendSuspend().requireRpcResult().result
        }
    }

    private fun TransactionReceipt.requireValid(hash: String): TransactionReceipt {
        check(transactionHash.equals(hash, ignoreCase = true) && !blockHash.isNullOrEmpty())
        // Web3j treats absent pre-Byzantium status as success. An incomplete modern receipt must be retried.
        val statusCode = Numeric.decodeQuantity(checkNotNull(status))
        check(statusCode == BigInteger.ZERO || statusCode == BigInteger.ONE)
        return this
    }

    private fun TransactionReceipt.toIncludedOutcomeOrNull(hash: String): EvmTransferOutcome.Included? {
        return runCatching { requireValid(hash) }.getOrNull()?.toIncludedOutcome()
    }

    private fun TransactionReceipt.toIncludedOutcome(): EvmTransferOutcome.Included {
        val actualFee = runCatching {
            if (this is OpStackReceipt) totalFee(jovian = true) else gasUsed * Numeric.decodeQuantity(effectiveGasPrice)
        }.getOrNull()
        val includedBlockNumber = runCatching { blockNumber }.getOrNull()

        return EvmTransferOutcome.Included(
            successful = isStatusOK,
            fee = actualFee,
            blockHash = blockHash,
            blockNumber = includedBlockNumber
        )
    }

    private enum class Trigger { POLL, HEAD }

    private fun checkTriggers(
        chain: Chain,
        timing: EvmWatchTiming,
        remainingHeadsWindow: Duration,
        pollingAge: Duration,
        startedAt: TimeMark
    ): Flow<Trigger> = channelFlow {
        if (remainingHeadsWindow.isPositive()) {
            launch {
                withTimeoutOrNull(remainingHeadsWindow) {
                    newHeads(chain.id).collect { send(Trigger.HEAD) }
                }
            }
        }

        while (true) {
            send(Trigger.POLL)
            delay(timing.pollIntervalForAge(pollingAge + startedAt.elapsedNow()))
        }
    }.conflate()

    private fun newHeads(chainId: String): Flow<Unit> = flow {
        chainRegistry.getSubscriptionEthereumApi(chainId)?.let { api -> emitAll(api.newHeadsFlow().map { Unit }) }
    }.catch { failure ->
        if (failure is CancellationException || failure is Error) throw failure
        // HTTP polling stays active when the heads subscription is unavailable.
    }

    private suspend fun <T> readRpc(query: suspend () -> T): Result<T>? = withTimeoutOrNull(5.seconds) {
        runCatching { query() }.onFailure { failure ->
            if (failure is CancellationException || failure is Error) throw failure
        }
    }
}
