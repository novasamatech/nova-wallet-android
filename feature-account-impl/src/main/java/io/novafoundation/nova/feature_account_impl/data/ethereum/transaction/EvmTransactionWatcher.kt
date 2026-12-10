package io.novafoundation.nova.feature_account_impl.data.ethereum.transaction

import io.novafoundation.nova.core.ethereum.Web3Api
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.evmExecutionWaitBudget
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.evmExpectedBlockTime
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
import kotlin.time.Duration.Companion.minutes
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
            return readRpc { chainRegistry.getCallEthereumApi(chain.id)?.receipt(hash) }?.getOrNull()?.toIncludedOutcome()
        }

        val startedAt = timeSource.markNow()
        val timing = EvmWatchTiming(chain.evmExpectedBlockTime)
        val nonceMonitor = nonce?.let { EvmNonceMonitor(it, timing.droppedWindow) }

        val remainingWatch = if (stale) chain.evmExecutionWaitBudget else TRANSFER_WATCH_LIMIT - age
        val pollingAge = if (stale) Duration.ZERO else age
        var lastCheck = -HEAD_CHECK_SPACING

        return try {
            withTimeoutOrNull(remainingWatch) {
                checkTriggers(chain, timing, chain.evmExecutionWaitBudget - age, pollingAge, startedAt)
                    .map { trigger ->
                        val elapsed = startedAt.elapsedNow()
                        if (trigger == Trigger.HEAD && elapsed - lastCheck < HEAD_CHECK_SPACING) return@map null
                        lastCheck = elapsed

                        val api = readRpc { chainRegistry.getCallEthereumApi(chain.id) }?.getOrNull()
                        api?.let { checkReceipt(it, hash, senderAddress, nonceMonitor, startedAt.elapsedNow()) }
                    }
                    .first { it != null }
                    ?.toIncludedOutcome()
            }
        } catch (_: EvmSubmissionException.Dropped) {
            EvmTransferOutcome.Dropped
        }
    }

    private suspend fun checkReceipt(
        api: Web3Api,
        hash: String,
        senderAddress: String,
        nonceMonitor: EvmNonceMonitor?,
        elapsed: Duration
    ): TransactionReceipt? {
        val receiptRead = readRpc { api.receipt(hash) } ?: return null
        if (receiptRead.isFailure) return null

        receiptRead.getOrNull()?.let { return it }
        if (nonceMonitor == null) return null

        val latestNonce = readRpc {
            api.ethGetTransactionCount(senderAddress, DefaultBlockParameterName.LATEST).sendSuspend().requireRpcResult().transactionCount
        }?.getOrNull() ?: return null

        if (!nonceMonitor.recordConfirmedNonce(latestNonce, elapsed)) return null

        val verification = readRpc { api.receipt(hash) } ?: return null
        if (verification.isFailure) return null

        return verification.getOrNull() ?: throw EvmSubmissionException.Dropped(hash)
    }

    private suspend fun Web3Api.receipt(hash: String): TransactionReceipt? {
        val receipt = ethGetTransactionReceipt(hash).sendSuspend().requireRpcResult().transactionReceipt.orElse(null) ?: return null
        check(receipt.transactionHash.equals(hash, ignoreCase = true) && !receipt.blockHash.isNullOrEmpty())
        receipt.status?.let { rawStatus ->
            val status = Numeric.decodeQuantity(rawStatus)
            check(status == BigInteger.ZERO || status == BigInteger.ONE)
        }
        return receipt
    }

    private fun TransactionReceipt.toIncludedOutcome(): EvmTransferOutcome.Included {
        val actualFee = runCatching { gasUsed * Numeric.decodeQuantity(effectiveGasPrice) }.getOrNull()
        val includedBlockNumber = runCatching { blockNumber }.getOrNull()

        return EvmTransferOutcome.Included(isStatusOK, actualFee, blockHash, includedBlockNumber)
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

private class EvmWatchTiming(blockTime: Duration) {

    private val pollInterval = blockTime.coerceIn(1.seconds, 4.seconds)

    val droppedWindow = maxOf(12.seconds, blockTime * 3)

    fun pollIntervalForAge(age: Duration): Duration = when {
        age >= 1.hours -> 1.minutes
        age >= 5.minutes -> 30.seconds
        age >= 1.minutes -> 12.seconds
        else -> pollInterval
    }
}
