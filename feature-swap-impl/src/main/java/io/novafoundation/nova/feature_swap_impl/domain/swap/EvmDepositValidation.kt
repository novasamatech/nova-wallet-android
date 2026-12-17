package io.novafoundation.nova.feature_swap_impl.domain.swap

import java.net.SocketTimeoutException
import io.novafoundation.nova.runtime.ethereum.EvmRpcException
import io.novafoundation.nova.common.validation.ValidationStatus
import io.novafoundation.nova.common.validation.ValidationSystem
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationFailure
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.feature_wallet_api.domain.validation.sufficientBalanceGeneric
import java.math.BigDecimal
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.domain.validation.context.AssetsValidationContext
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.ext.commissionAsset
import io.novafoundation.nova.runtime.ext.fullId
import io.novasama.substrate_sdk_android.hash.isPositive
import javax.inject.Inject
import kotlinx.coroutines.coroutineScope

class EvmDepositValidation @Inject constructor(
    private val assetSourceRegistry: AssetSourceRegistry,
    private val assetsValidationContextFactory: AssetsValidationContext.Factory,
) {

    // The deposit address first becomes available after the provider has created the order.
    @Throws(SocketTimeoutException::class, EvmRpcException::class)
    suspend fun canSubmit(transfer: WeightedAssetTransfer, reviewed: EvmFee): Boolean = coroutineScope {
        val pay = transfer.originChainAsset
        val native = transfer.originChain.commissionAsset
        if (reviewed.asset.fullId != native.fullId || transfer.recipientAccountId.value.all { it == 0.toByte() }) {
            return@coroutineScope false
        }

        val transfers = assetSourceRegistry.sourceFor(pay).transfers
        val required = transfers.calculateFeeForSubmission(transfer, this) as? EvmFee ?: return@coroutineScope false
        if (!reviewed.covers(required)) return@coroutineScope false

        // Re-read both balances for the wallet that approved the order. Max never changes the exact deposit.
        val assets = assetsValidationContextFactory.create(transfer.sender.id)
        val nativeBalance = assets.getAsset(native).transferableInPlanks
        val payingNative = pay.fullId == native.fullId
        val principalBalance = if (payingNative) nativeBalance else assets.getAsset(pay).transferableInPlanks
        val balances = ValidationSystem<WeightedAssetTransfer, SwapValidationFailure> {
            sufficientBalanceGeneric(
                available = { pay.amountFromPlanks(principalBalance) },
                amount = { it.amount },
                fee = { if (payingNative) native.amountFromPlanks(reviewed.amount) else BigDecimal.ZERO },
                error = { SwapValidationFailure.NotEnoughFunds.InUsedAsset }
            )
            if (!payingNative) {
                sufficientBalanceGeneric(
                    available = { native.amountFromPlanks(nativeBalance) },
                    fee = { native.amountFromPlanks(reviewed.amount) },
                    error = {
                        SwapValidationFailure.InsufficientBalance.CannotPayFee(feeAsset = native, balance = nativeBalance, fee = reviewed.amount)
                    }
                )
            }
        }
        balances.validate(transfer).getOrThrow() is ValidationStatus.Valid
    }

    private fun EvmFee.covers(required: EvmFee): Boolean {
        if (submissionOrigin != required.submissionOrigin || asset.fullId != required.asset.fullId) return false
        if (!required.gasLimit.isPositive() || gasLimit < required.gasLimit) return false

        // A new EIP-1559 suggestion can exceed the original cap while the actual base fee still fits.
        val pricing = gasPricing
        val current = required.gasPricing
        return when (pricing) {
            is GasPricing.Legacy -> current is GasPricing.Legacy && pricing.gasPrice >= current.gasPrice
            is GasPricing.Eip1559 -> {
                if (current !is GasPricing.Eip1559) return false
                val baseFee = current.expectedFeePerGas - current.maxPriorityFeePerGas
                pricing.maxFeePerGas >= baseFee + pricing.maxPriorityFeePerGas
            }
        }
    }
}
