package io.novafoundation.nova.feature_account_api.data.ethereum.transaction

import java.net.SocketTimeoutException
import io.novafoundation.nova.runtime.ethereum.EvmRpcException
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.model.Fee
import io.novafoundation.nova.runtime.ethereum.transaction.builder.EvmTransactionBuilder
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import org.web3j.tx.gas.DefaultGasProvider
import java.math.BigInteger
import kotlin.time.Duration

typealias EvmTransactionBuilding = EvmTransactionBuilder.() -> Unit

class SignedEvmTransaction(
    val submission: ExtrinsicSubmission.Evm,
    val broadcast: suspend () -> Unit
)

interface EvmTransactionService {

    /** A null fallback requires a successful estimate for the exact transaction. */
    @Throws(SocketTimeoutException::class, EvmRpcException::class)
    suspend fun calculateFee(
        chainId: ChainId,
        origin: TransactionOrigin,
        fallbackGasLimit: BigInteger? = DefaultGasProvider.GAS_LIMIT,
        building: EvmTransactionBuilding,
    ): Fee

    suspend fun signTransaction(
        chainId: ChainId,
        presetFee: Fee?,
        origin: TransactionOrigin,
        fallbackGasLimit: BigInteger = DefaultGasProvider.GAS_LIMIT,
        building: EvmTransactionBuilding,
    ): Result<SignedEvmTransaction>

    suspend fun confirmedNonce(chainId: ChainId, sender: String): BigInteger

    suspend fun trackTransfer(
        chain: Chain,
        hash: String,
        senderAddress: String,
        nonce: BigInteger?,
        age: Duration,
        recheckStaleNonce: Boolean = false
    ): EvmTransferOutcome?
}
