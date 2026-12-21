package io.novafoundation.nova.runtime.ethereum.transaction

import io.novafoundation.nova.common.utils.toEcdsaSignatureData
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novasama.substrate_sdk_android.extensions.toHexString
import io.novasama.substrate_sdk_android.runtime.AccountId
import io.novasama.substrate_sdk_android.runtime.extrinsic.signer.Signer
import io.novasama.substrate_sdk_android.runtime.extrinsic.signer.SignerPayloadRaw
import org.web3j.crypto.RawTransaction
import org.web3j.crypto.TransactionEncoder
import org.web3j.crypto.transaction.type.Transaction1559
import java.math.BigInteger

fun GasPricing.createRawTransaction(
    chainId: Long,
    nonce: BigInteger,
    gasLimit: BigInteger,
    to: String?,
    value: BigInteger,
    data: String
): RawTransaction = when (this) {
    is GasPricing.Legacy -> RawTransaction.createTransaction(nonce, gasPrice, gasLimit, to, value, data)
    is GasPricing.Eip1559 -> RawTransaction.createTransaction(chainId, nonce, gasLimit, to, value, data, maxPriorityFeePerGas, maxFeePerGas)
}

fun RawTransaction.unsignedBytes(chainId: Long): ByteArray {
    val typedTransaction = transaction as? Transaction1559
    return if (typedTransaction == null) {
        TransactionEncoder.encode(this, chainId)
    } else {
        require(typedTransaction.chainId == chainId) { "Transaction chain ID does not match the requested chain" }
        TransactionEncoder.encode(this)
    }
}

suspend fun RawTransaction.signEvmTransaction(signer: Signer, accountId: AccountId, chainId: Long): String {
    val unsignedBytes = unsignedBytes(chainId)
    val signature = signer.signRaw(SignerPayloadRaw(unsignedBytes, accountId)).toEcdsaSignatureData()
    val encodedSignature = if (transaction !is Transaction1559) TransactionEncoder.createEip155SignatureData(signature, chainId) else signature

    return TransactionEncoder.encode(this, encodedSignature).toHexString(withPrefix = true)
}
