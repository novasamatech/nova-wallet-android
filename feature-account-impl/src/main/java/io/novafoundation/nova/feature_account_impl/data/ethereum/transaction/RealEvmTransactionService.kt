package io.novafoundation.nova.feature_account_impl.data.ethereum.transaction

import io.novasama.substrate_sdk_android.runtime.AccountId
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.ext.usesOpStackFees
import io.novafoundation.nova.runtime.ethereum.transaction.builder.RealEvmTransactionBuilder
import io.novafoundation.nova.runtime.ethereum.transaction.unsignedBytes
import io.novafoundation.nova.common.utils.castOrNull
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.core.ethereum.Web3Api
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransactionBuilding
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransactionService
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.SignedEvmTransaction
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.TransactionOrigin
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.data.model.Fee
import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novafoundation.nova.feature_account_api.data.signer.SignerProvider
import io.novafoundation.nova.feature_account_api.data.signer.SubmissionHierarchy
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.interfaces.requireMetaAccountFor
import io.novafoundation.nova.feature_account_api.domain.model.requireAccountIdIn
import io.novafoundation.nova.feature_account_api.domain.model.requireAddressIn
import io.novafoundation.nova.runtime.ethereum.EvmRpcException
import io.novafoundation.nova.runtime.ethereum.gas.GasPriceProviderFactory
import io.novafoundation.nova.runtime.ethereum.requireRpcResult
import io.novafoundation.nova.runtime.ethereum.sendSuspend
import io.novafoundation.nova.runtime.ethereum.transaction.builder.EvmTransactionBuilder
import io.novafoundation.nova.runtime.ethereum.transaction.signEvmTransaction
import io.novafoundation.nova.runtime.ext.commissionAsset
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.runtime.multiNetwork.getCallEthereumApiOrThrow
import kotlinx.coroutines.withTimeoutOrNull
import org.web3j.crypto.Hash
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.methods.request.Transaction
import java.math.BigInteger
import java.net.SocketTimeoutException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val PRE_SIGNING_RPC_TIMEOUT = 15.seconds

internal class RealEvmTransactionService(
    private val accountRepository: AccountRepository,
    private val chainRegistry: ChainRegistry,
    private val signerProvider: SignerProvider,
    private val gasPriceProviderFactory: GasPriceProviderFactory,
    private val watcher: EvmTransactionWatcher,
) : EvmTransactionService {

    override suspend fun calculateFee(
        chainId: ChainId,
        origin: TransactionOrigin,
        fallbackGasLimit: BigInteger?,
        building: EvmTransactionBuilding
    ): Fee {
        val web3Api = chainRegistry.getCallEthereumApiOrThrow(chainId)
        val chain = chainRegistry.getChain(chainId)

        val submittingMetaAccount = accountRepository.requireMetaAccountFor(origin, chainId)
        val submittingAddress = submittingMetaAccount.requireAddressIn(chain)

        val txBuilder = EvmTransactionBuilder().apply(building)

        return web3Api.estimateFee(
            chain = chain,
            submissionOrigin = SubmissionOrigin.singleOrigin(submittingMetaAccount.requireAccountIdIn(chain)),
            builder = txBuilder,
            sender = submittingAddress,
            fallbackGasLimit = fallbackGasLimit
        )
    }

    override suspend fun signTransaction(
        chainId: ChainId,
        presetFee: Fee?,
        origin: TransactionOrigin,
        fallbackGasLimit: BigInteger,
        building: EvmTransactionBuilding
    ): Result<SignedEvmTransaction> = runCatchingCancellable {
        val chain = chainRegistry.getChain(chainId)
        val wallet = accountRepository.requireMetaAccountFor(origin, chainId)
        val senderAddress = wallet.requireAddressIn(chain)
        val accountId = wallet.requireAccountIdIn(chain)
        val submissionOrigin = SubmissionOrigin.singleOrigin(accountId)
        val api = chainRegistry.getCallEthereumApiOrThrow(chainId)
        val builder = EvmTransactionBuilder().apply(building)

        val estimateNonce = if (presetFee == null && chain.usesOpStackFees) api.getNonce(senderAddress) else null
        val fee = presetFee?.castOrNull<EvmFee>() ?: api.estimateFee(
            chain = chain,
            submissionOrigin = submissionOrigin,
            builder = builder,
            sender = senderAddress,
            nonce = estimateNonce,
            fallbackGasLimit = fallbackGasLimit
        )

        val nonce = estimateNonce ?: api.getNonce(senderAddress)
        val ethereumChainId = chain.addressPrefix.toLong()
        val transaction = builder.buildForSign(ethereumChainId, nonce, fee.gasPricing, fee.gasLimit)
        val signer = signerProvider.rootSignerFor(wallet)
        val signedBytes = transaction.signEvmTransaction(signer, accountId, ethereumChainId)

        val submission = ExtrinsicSubmission.Evm(
            hash = Hash.sha3(signedBytes),
            submissionOrigin = submissionOrigin,
            submissionHierarchy = SubmissionHierarchy(wallet, CallExecutionType.IMMEDIATE),
            nonce = nonce
        )
        SignedEvmTransaction(
            submission = submission,
            signedBytes = signedBytes,
            broadcast = { api.broadcast(signedBytes, submission.hash) }
        )
    }

    override suspend fun rebroadcast(chainId: ChainId, signedBytes: String, hash: String) {
        chainRegistry.getCallEthereumApiOrThrow(chainId).broadcast(signedBytes, hash)
    }

    override suspend fun estimateNativeSweep(chain: Chain, sender: AccountId, balance: BigInteger): EvmFee {
        val api = chainRegistry.getCallEthereumApiOrThrow(chain.id)
        val builder = EvmTransactionBuilder().apply { nativeTransfer(balance, sender) }
        return api.estimateFee(
            chain = chain,
            submissionOrigin = SubmissionOrigin.singleOrigin(sender),
            builder = builder,
            sender = chain.addressOf(sender),
            fallbackGasLimit = null
        )
    }

    override suspend fun confirmedNonce(chainId: ChainId, sender: String): BigInteger {
        val api = chainRegistry.getCallEthereumApiOrThrow(chainId)
        return api.ethGetTransactionCount(sender, DefaultBlockParameterName.LATEST)
            .sendSuspend()
            .requireRpcResult()
            .transactionCount
    }

    override suspend fun trackTransfer(
        chain: Chain,
        hash: String,
        senderAddress: String,
        nonce: BigInteger?,
        age: Duration,
        recheckStaleNonce: Boolean
    ): EvmTransferOutcome? {
        return watcher.trackTransfer(chain, hash, senderAddress, nonce, age, recheckStaleNonce)
    }

    @Throws(SocketTimeoutException::class, EvmRpcException::class)
    private suspend fun Web3Api.getNonce(address: String): BigInteger = readBeforeSigning {
        ethGetTransactionCount(address, DefaultBlockParameterName.PENDING)
            .sendSuspend()
            .requireRpcResult()
            .transactionCount
    }

    @Throws(SocketTimeoutException::class, EvmRpcException::class)
    private suspend fun Web3Api.estimateFee(
        chain: Chain,
        submissionOrigin: SubmissionOrigin,
        builder: RealEvmTransactionBuilder,
        sender: String,
        fallbackGasLimit: BigInteger?,
        nonce: BigInteger? = null
    ): EvmFee {
        val gasProvider = gasPriceProviderFactory.createKnown(chain.id)
        return readBeforeSigning {
            val pricing = gasProvider.getGasPricing()
            val limit = gasLimitOrDefault(builder.buildForFee(sender), fallbackGasLimit)
            val execution = EvmFee(
                gasLimit = limit,
                gasPricing = pricing,
                submissionOrigin = submissionOrigin,
                asset = chain.commissionAsset
            )
            if (!chain.usesOpStackFees) return@readBeforeSigning execution

            val chainId = chain.addressPrefix.toLong()
            val transaction = builder.buildForSign(chainId, nonce ?: getNonce(sender), pricing, limit)
            withOpStackFees(execution, transaction.unsignedBytes(chainId), sender)
        }
    }

    @Throws(SocketTimeoutException::class)
    private suspend fun <T : Any> readBeforeSigning(query: suspend () -> T): T {
        return withTimeoutOrNull(PRE_SIGNING_RPC_TIMEOUT) { query() }
            ?: throw SocketTimeoutException("EVM RPC timed out before signing")
    }

    @Throws(EvmRpcException::class)
    private suspend fun Web3Api.gasLimitOrDefault(tx: Transaction, default: BigInteger?): BigInteger {
        return runCatchingCancellable {
            ethEstimateGas(tx).sendSuspend().amountUsed
        }.getOrElse { failure ->
            if (failure !is EvmRpcException || default == null) throw failure
            default
        }
    }
}
