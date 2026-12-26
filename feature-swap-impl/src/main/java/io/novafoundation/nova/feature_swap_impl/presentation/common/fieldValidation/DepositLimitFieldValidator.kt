package io.novafoundation.nova.feature_swap_impl.presentation.common.fieldValidation

import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.formatting.decimalFormatterFor
import io.novafoundation.nova.common.utils.withTokenSymbol
import io.novafoundation.nova.common.validation.FieldValidationResult
import io.novafoundation.nova.common.validation.FieldValidator
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.swap.QuoteProviderException.DepositLimit
import io.novafoundation.nova.feature_swap_impl.presentation.main.QuotingState
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import java.math.RoundingMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapLatest

class DepositLimitFieldValidator @AssistedInject constructor(
    private val resourceManager: ResourceManager,
    private val chainRegistry: ChainRegistry,
    @Assisted private val quotingState: Flow<QuotingState>,
) : FieldValidator {

    companion object {

        const val ERROR_TAG = "SwapDepositLimit"
    }

    @AssistedFactory
    interface Factory {

        fun create(quotingState: Flow<QuotingState>): DepositLimitFieldValidator
    }

    override fun observe(inputStream: Flow<String>): Flow<FieldValidationResult> = quotingState.mapLatest { state ->
        when (state) {
            is QuotingState.PayLimit -> FieldValidationResult.Error(reason = formatLimit(state), tag = ERROR_TAG)
            QuotingState.Default, QuotingState.Loading, is QuotingState.Loaded, is QuotingState.Error -> FieldValidationResult.Ok
        }
    }

    private suspend fun formatLimit(state: QuotingState.PayLimit): String {
        val limit = state.limit
        val asset = limit.asset
        val amount = when (limit) {
            is DepositLimit.BelowMinimum -> limit.minimum
            is DepositLimit.AboveMaximum -> limit.maximum ?: run {
                val network = chainRegistry.getChain(asset.chainId).name
                return resourceManager.getString(R.string.swap_deposit_above_limit, network, asset.symbol.value)
            }
        }
        val formatter = decimalFormatterFor("#,##0").apply {
            maximumFractionDigits = asset.precision.value
            roundingMode = RoundingMode.UNNECESSARY
        }
        val formattedAmount = formatter.format(asset.amountFromPlanks(amount)).withTokenSymbol(asset.symbol)
        return if (state.isIntermediateDeposit) {
            val message = when (limit) {
                is DepositLimit.BelowMinimum -> R.string.swap_minimum_deposit_amount
                is DepositLimit.AboveMaximum -> R.string.swap_maximum_deposit_amount
            }
            val network = chainRegistry.getChain(asset.chainId).name
            resourceManager.getString(message, network, formattedAmount)
        } else {
            val message = when (limit) {
                is DepositLimit.BelowMinimum -> R.string.swap_minimum_swap_amount
                is DepositLimit.AboveMaximum -> R.string.swap_maximum_swap_amount
            }
            resourceManager.getString(message, formattedAmount)
        }
    }
}
