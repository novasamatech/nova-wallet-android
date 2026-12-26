package io.novafoundation.nova.feature_account_impl.data.ethereum.transaction

import org.web3j.crypto.Hash
import io.novafoundation.nova.core.ethereum.Web3Api
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.runtime.ethereum.EvmRpcException
import io.novafoundation.nova.runtime.ethereum.requireRpcResult
import io.novafoundation.nova.runtime.ethereum.sendSuspend
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

private val ambiguousRejections = listOf(
    "already known",
    "alreadyknown",
    "known transaction",
    "already imported",
    "nonce too low",
    "oldnonce",
    "replacement transaction underpriced",
    "gas price too low to replace"
)

private val definitiveRejections = listOf(
    "underpriced",
    "less than block base fee",
    "insufficient funds",
    "intrinsic gas too low",
    "exceeds block gas limit",
    "higher than max fee per gas",
    "exceeds the configured cap",
    "invalid sender",
    "invalid signature",
    "invalid chain id",
    "only replay-protected",
    "oversized data"
)

internal fun EvmRpcException.isDefinitiveSendRejection(): Boolean {
    val normalizedMessage = message.orEmpty().lowercase().replace('_', ' ')
    return ambiguousRejections.none(normalizedMessage::contains) && definitiveRejections.any(normalizedMessage::contains)
}

private val BROADCAST_TIMEOUT = 15.seconds

internal suspend fun Web3Api.broadcast(signedBytes: String, hash: String) {
    require(Hash.sha3(signedBytes).equals(hash, ignoreCase = true)) { "Signed transaction hash mismatch" }
    val acknowledged = try {
        withTimeoutOrNull(BROADCAST_TIMEOUT) {
            ethSendRawTransaction(signedBytes).sendSuspend().requireRpcResult().transactionHash
        }
    } catch (error: EvmRpcException) {
        if (error.isDefinitiveSendRejection()) throw EvmSubmissionException.Rejected(hash, error)
        throw EvmSubmissionException.Pending(hash, error)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        throw EvmSubmissionException.Pending(hash, failure)
    }

    if (!hash.equals(acknowledged, ignoreCase = true)) throw EvmSubmissionException.Pending(hash)
}
