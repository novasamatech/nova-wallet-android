package io.novafoundation.nova.feature_external_sign_impl.data.evmApi

import io.novafoundation.nova.runtime.ethereum.gas.GasPriceProvider
import io.novafoundation.nova.runtime.ethereum.gas.GasPriceProviderFactory
import io.novafoundation.nova.feature_external_sign_api.model.signPayload.evm.EvmChainSource
import io.novafoundation.nova.feature_external_sign_api.model.signPayload.evm.EvmChainSource.UnknownChainOptions
import io.novafoundation.nova.runtime.ethereum.sendSuspend
import io.novafoundation.nova.runtime.ethereum.requireRpcResult
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.ethereum.transaction.createRawTransaction
import io.novafoundation.nova.runtime.ethereum.transaction.signEvmTransaction
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.findEvmChain
import io.novafoundation.nova.runtime.multiNetwork.getCallEthereumApi
import io.novasama.substrate_sdk_android.runtime.AccountId
import io.novasama.substrate_sdk_android.runtime.extrinsic.signer.Signer
import okhttp3.OkHttpClient
import org.web3j.crypto.RawTransaction
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.methods.request.Transaction
import org.web3j.protocol.http.HttpService
import java.math.BigInteger

private val MAX_UINT256 = BigInteger.ONE.shiftLeft(256) - BigInteger.ONE

class FormedEvmTransaction(val transaction: RawTransaction, val gasPricing: GasPricing)

interface EvmApi {

    suspend fun formTransaction(
        fromAddress: String,
        toAddress: String,
        data: String?,
        value: BigInteger?,
        nonce: BigInteger? = null,
        gasLimit: BigInteger? = null,
        gasPricing: GasPricing? = null,
        requestedPricing: RequestedGasPricing = RequestedGasPricing.Automatic,
    ): FormedEvmTransaction

    /**
     * @return hash of submitted transaction
     */
    suspend fun sendTransaction(
        transaction: RawTransaction,
        signer: Signer,
        accountId: AccountId,
        ethereumChainId: Long,
    ): String

    /**
     * @return signed transaction, ready to be send by eth_sendRawTransaction
     */
    suspend fun signTransaction(
        transaction: RawTransaction,
        signer: Signer,
        accountId: AccountId,
        ethereumChainId: Long,
    ): String

    suspend fun getAccountBalance(address: String): BigInteger

    fun shutdown()
}

class EvmApiFactory(
    private val okHttpClient: OkHttpClient,
    private val chainRegistry: ChainRegistry,
    private val gasPriceProviderFactory: GasPriceProviderFactory,
) {

    suspend fun create(chainSource: EvmChainSource): EvmApi? {
        val knownChain = chainRegistry.findEvmChain(chainSource.evmChainId)
        val knownWeb3jApi = knownChain?.let { chainRegistry.getCallEthereumApi(it.id) }
        val forceLegacy = knownChain?.forcesLegacyEvmTransactions == true
        val unknownChainOptions = chainSource.unknownChainOptions

        return when {
            knownWeb3jApi != null -> {
                Web3JEvmApi(
                    web3 = knownWeb3jApi,
                    chainId = chainSource.evmChainId.toLong(),
                    shouldShutdown = false,
                    forceLegacy = forceLegacy,
                    gasPriceProvider = gasPriceProviderFactory.create(knownWeb3jApi, forceLegacy)
                )
            }

            unknownChainOptions is UnknownChainOptions.WithFallBack -> {
                val web3Api = createWeb3j(unknownChainOptions.evmChain.rpcUrl)

                Web3JEvmApi(
                    web3 = web3Api,
                    chainId = chainSource.evmChainId.toLong(),
                    shouldShutdown = true,
                    forceLegacy = forceLegacy,
                    gasPriceProvider = gasPriceProviderFactory.create(web3Api, forceLegacy)
                )
            }

            else -> null
        }
    }

    private fun createWeb3j(url: String): Web3j {
        return Web3j.build(HttpService(url, okHttpClient))
    }
}

internal class Web3JEvmApi(
    private val web3: Web3j,
    private val chainId: Long,
    private val shouldShutdown: Boolean,
    private val gasPriceProvider: GasPriceProvider,
    private val forceLegacy: Boolean = false,
) : EvmApi {

    override suspend fun formTransaction(
        fromAddress: String,
        toAddress: String,
        data: String?,
        value: BigInteger?,
        nonce: BigInteger?,
        gasLimit: BigInteger?,
        gasPricing: GasPricing?,
        requestedPricing: RequestedGasPricing,
    ): FormedEvmTransaction {
        requestedPricing.requireSupported(forceLegacy)
        val finalGasPricing = gasPricing ?: resolvePricing(requestedPricing)
        require(requestedPricing.matches(finalGasPricing)) { "Confirmed fee conflicts with the requested transaction" }
        val finalNonce = nonce ?: getNonce(fromAddress)

        val dataOrDefault = data.orEmpty()

        val finalGasLimit = gasLimit ?: run {
            val forFeeEstimatesTx = Transaction.createFunctionCallTransaction(
                fromAddress,
                finalNonce,
                null,
                null,
                toAddress,
                value,
                dataOrDefault
            )

            estimateGasLimit(forFeeEstimatesTx)
        }

        val transaction = finalGasPricing.createRawTransaction(
            chainId = chainId,
            nonce = finalNonce,
            gasLimit = finalGasLimit,
            to = toAddress,
            value = value ?: BigInteger.ZERO,
            data = dataOrDefault
        )

        return FormedEvmTransaction(transaction, finalGasPricing)
    }

    private suspend fun resolvePricing(request: RequestedGasPricing): GasPricing = when (request) {
        RequestedGasPricing.Automatic -> gasPriceProvider.getGasPricing()
        is RequestedGasPricing.Legacy -> GasPricing.Legacy(request.price ?: web3.ethGasPrice().sendSuspend().requireRpcResult().gasPrice)
        is RequestedGasPricing.Dynamic -> {
            val block = web3.ethGetBlockByNumber(DefaultBlockParameterName.LATEST, false).sendSuspend().requireRpcResult().block
            require(block?.baseFeePerGasRaw != null) { "Network does not support EIP-1559 fees" }
            val baseFee = block.baseFeePerGas
            val priority = request.priority ?: run {
                val suggested = web3.ethMaxPriorityFeePerGas().sendSuspend().requireRpcResult().maxPriorityFeePerGas
                val defaultPriority = GasPricing.Eip1559.fromBaseFee(baseFee, suggested).maxPriorityFeePerGas
                request.cap?.let(defaultPriority::min) ?: defaultPriority
            }
            val cap = request.cap ?: (baseFee * 2.toBigInteger() + priority).min(MAX_UINT256)
            GasPricing.Eip1559(
                maxPriorityFeePerGas = priority,
                maxFeePerGas = cap,
                expectedFeePerGas = cap.min(baseFee + priority)
            )
        }
    }

    override suspend fun sendTransaction(
        transaction: RawTransaction,
        signer: Signer,
        accountId: AccountId,
        ethereumChainId: Long,
    ): String {
        val signedRawTransaction = signTransaction(transaction, signer, accountId, ethereumChainId)

        return sendTransaction(signedRawTransaction)
    }

    override suspend fun signTransaction(
        transaction: RawTransaction,
        signer: Signer,
        accountId: AccountId,
        ethereumChainId: Long
    ): String {
        return transaction.signEvmTransaction(signer, accountId, ethereumChainId)
    }

    override suspend fun getAccountBalance(address: String): BigInteger {
        return web3.ethGetBalance(address, DefaultBlockParameterName.LATEST).sendSuspend().requireRpcResult().balance
    }

    override fun shutdown() {
        if (shouldShutdown) web3.shutdown()
    }

    private suspend fun sendTransaction(transactionData: String): String {
        return web3.ethSendRawTransaction(transactionData).sendSuspend().requireRpcResult().transactionHash
    }

    private suspend fun getNonce(address: String): BigInteger {
        return web3.ethGetTransactionCount(address, DefaultBlockParameterName.PENDING)
            .sendSuspend().requireRpcResult().transactionCount
    }

    private suspend fun estimateGasLimit(tx: Transaction): BigInteger {
        return web3.ethEstimateGas(tx).sendSuspend().requireRpcResult().amountUsed
    }
}
