package io.novafoundation.nova.feature_swap_impl.presentation.common.fieldValidation

import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.formatting.toStripTrailingZerosString
import io.novafoundation.nova.common.utils.withTokenSymbol
import io.novafoundation.nova.common.validation.FieldValidationResult
import io.novafoundation.nova.common.validation.FieldValidator
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.swap.QuoteProviderException.DepositLimit
import io.novafoundation.nova.feature_swap_impl.presentation.main.QuotingState
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapLatest

class DepositLimitFieldValidator @AssistedInject constructor(
    private val resourceManager: ResourceManager,
    private val chainRegistry: ChainRegistry,
    @Assisted private val quotingState: Flow<QuotingState>,
) : FieldValidator {

    @AssistedFactory
    interface Factory {

        fun create(quotingState: Flow<QuotingState>): DepositLimitFieldValidator
    }

    override fun observe(inputStream: Flow<String>): Flow<FieldValidationResult> = quotingState.mapLatest { state ->
        when (state) {
            is QuotingState.PayLimit -> FieldValidationResult.Error(formatLimit(state.limit))
            QuotingState.Default, QuotingState.Loading, is QuotingState.Loaded, is QuotingState.Error -> FieldValidationResult.Ok
        }
    }

    private suspend fun formatLimit(limit: DepositLimit): String {
        val asset = limit.asset
        val network = chainRegistry.getChain(asset.chainId).name
        val (message, amount) = when (limit) {
            is DepositLimit.BelowMinimum -> R.string.swap_minimum_deposit_amount to limit.minimum
            is DepositLimit.AboveMaximum -> {
                val maximum = limit.maximum ?: return resourceManager.getString(R.string.swap_deposit_above_limit, network)
                R.string.swap_maximum_deposit_amount to maximum
            }
        }
        val formattedAmount = asset.amountFromPlanks(amount).toStripTrailingZerosString().withTokenSymbol(asset.symbol)
        return resourceManager.getString(message, network, formattedAmount)
    }
}
