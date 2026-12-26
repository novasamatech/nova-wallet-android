package io.novafoundation.nova.feature_account_impl.data.ethereum.transaction

import io.novafoundation.nova.core.ethereum.Web3Api
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.runtime.ethereum.EvmRpcException
import io.novafoundation.nova.runtime.ethereum.requireRpcResult
import io.novafoundation.nova.runtime.ethereum.sendSuspend
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.web3j.abi.FunctionEncoder
import org.web3j.abi.datatypes.DynamicBytes
import org.web3j.abi.datatypes.Function
import org.web3j.abi.datatypes.Type
import org.web3j.abi.datatypes.generated.Uint256
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.methods.request.Transaction
import org.web3j.utils.Numeric
import java.math.BigInteger

private const val GAS_PRICE_ORACLE = "0x420000000000000000000000000000000000000F"

private val ABI_UINT = Regex("0x[0-9a-fA-F]{64}")

@Throws(EvmRpcException::class)
internal suspend fun Web3Api.withOpStackFees(execution: EvmFee, unsigned: ByteArray, sender: String): EvmFee = coroutineScope {
    val estimate = async { oracleFee(sender, "getL1Fee", DynamicBytes(unsigned)) }
    val upperBound = async { oracleFee(sender, "getL1FeeUpperBound", Uint256(unsigned.size.toBigInteger())) }
    val operator = oracleFee(sender, "getOperatorFee", Uint256(execution.gasLimit))
    execution.copy(
        additionalFee = estimate.await() + operator,
        additionalFeeReserve = maxOf(upperBound.await(), estimate.await()) + operator
    )
}

@Throws(EvmRpcException::class)
private suspend fun Web3Api.oracleFee(sender: String, method: String, argument: Type<*>): BigInteger {
    val data = FunctionEncoder.encode(Function(method, listOf(argument), emptyList()))
    val call = Transaction.createEthCallTransaction(sender, GAS_PRICE_ORACLE, data)
    val result = ethCall(call, DefaultBlockParameterName.LATEST).sendSuspend().requireRpcResult().value
    if (result == null || !ABI_UINT.matches(result)) {
        throw EvmRpcException(EvmRpcException.Type.UNKNOWN, "Invalid GasPriceOracle response for $method")
    }
    return Numeric.toBigInt(result)
}
