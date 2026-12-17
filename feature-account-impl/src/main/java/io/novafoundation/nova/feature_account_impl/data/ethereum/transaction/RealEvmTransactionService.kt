package io.novafoundation.nova.feature_account_impl.data.ethereum.transaction

import io.novafoundation.nova.runtime.ethereum.requireRpcResult
import io.novafoundation.nova.common.utils.castOrNull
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
import io.novafoundation.nova.runtime.ethereum.sendSuspend
import io.novafoundation.nova.runtime.ethereum.transaction.builder.EvmTransactionBuilder
import io.novafoundation.nova.runtime.ethereum.transaction.signEvmTransaction
import io.novafoundation.nova.runtime.ext.commissionAsset
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.runtime.multiNetwork.getCallEthereumApiOrThrow
import org.web3j.crypto.Hash
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.methods.request.Transaction
import kotlin.time.Duration
import java.math.BigInteger
import kotlinx.coroutines.CancellationException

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
        fallbackGasLimit: BigInteger,
        building: EvmTransactionBuilding
    ): Fee {
        val web3Api = chainRegistry.getCallEthereumApiOrThrow(chainId)
        val chain = chainRegistry.getChain(chainId)

        val submittingMetaAccount = accountRepository.requireMetaAccountFor(origin, chainId)
        val submittingAddress = submittingMetaAccount.requireAddressIn(chain)

        val txBuilder = EvmTransactionBuilder().apply(building)
        val txForFee = txBuilder.buildForFee(submittingAddress)

        val gasPricing = gasPriceProviderFactory.createKnown(chainId).getGasPricing()
        val gasLimit = web3Api.gasLimitOrDefault(txForFee, fallbackGasLimit)

        return EvmFee(
            gasLimit = gasLimit,
            gasPricing = gasPricing,
            submissionOrigin = SubmissionOrigin.singleOrigin(submittingMetaAccount.requireAccountIdIn(chain)),
            asset = chain.commissionAsset
        )
    }

    override suspend fun signTransaction(
        chainId: ChainId,
        presetFee: Fee?,
        origin: TransactionOrigin,
        fallbackGasLimit: BigInteger,
        building: EvmTransactionBuilding
    ): Result<SignedEvmTransaction> = runCatching {
        val chain = chainRegistry.getChain(chainId)
        val wallet = accountRepository.requireMetaAccountFor(origin, chainId)
        val senderAddress = wallet.requireAddressIn(chain)
        val accountId = wallet.requireAccountIdIn(chain)
        val submissionOrigin = SubmissionOrigin.singleOrigin(accountId)
        val api = chainRegistry.getCallEthereumApiOrThrow(chainId)
        val builder = EvmTransactionBuilder().apply(building)

        val fee = presetFee?.castOrNull<EvmFee>() ?: run {
            val pricing = gasPriceProviderFactory.createKnown(chainId).getGasPricing()
            val gasLimit = api.gasLimitOrDefault(builder.buildForFee(senderAddress), fallbackGasLimit)

            EvmFee(
                gasLimit = gasLimit,
                gasPricing = pricing,
                submissionOrigin = submissionOrigin,
                asset = chain.commissionAsset
            )
        }

        val nonce = api.getNonce(senderAddress)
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
            broadcast = { api.broadcast(signedBytes, submission.hash) }
        )
    }.onFailure { failure ->
        if (failure is CancellationException || failure is Error) throw failure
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

    private suspend fun Web3Api.getNonce(address: String): BigInteger {
        return ethGetTransactionCount(address, DefaultBlockParameterName.PENDING)
            .sendSuspend()
            .requireRpcResult()
            .transactionCount
    }

    private suspend fun Web3Api.gasLimitOrDefault(tx: Transaction, default: BigInteger): BigInteger = try {
        ethEstimateGas(tx).sendSuspend().amountUsed
    } catch (rpcException: EvmRpcException) {
        default
    }
}
