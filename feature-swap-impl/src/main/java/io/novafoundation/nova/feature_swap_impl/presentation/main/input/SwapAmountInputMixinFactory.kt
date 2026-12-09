package io.novafoundation.nova.feature_swap_impl.presentation.main.input

import androidx.annotation.StringRes
import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.validation.FieldValidator
import io.novafoundation.nova.feature_account_api.presenatation.chain.getAssetIconOrFallback
import io.novafoundation.nova.feature_account_api.presenatation.chain.iconOrFallback
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.presentation.main.input.SwapAmountInputMixin.SwapInputAssetModel
import io.novafoundation.nova.feature_wallet_api.domain.model.Token
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.formatPlanks
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.amountChooser.AmountChooserMixinBase
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.amountChooser.AmountChooserMixinBase.InputState
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.amountChooser.BaseAmountChooserProvider
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.amountChooser.DefaultFiatFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.amountChooser.MaxClick
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.amountChooser.maxAction.MaxActionProvider
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.amountChooser.maxAction.MaxAvailableBalance
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

class SwapAmountInputMixinFactory(
    private val chainRegistry: ChainRegistry,
    private val resourceManager: ResourceManager,
    private val assetIconProvider: AssetIconProvider
) {

    fun create(
        coroutineScope: CoroutineScope,
        tokenFlow: Flow<Token?>,
        @StringRes emptyAssetTitle: Int,
        maxActionProvider: MaxActionProvider? = null,
        fiatFormatter: AmountChooserMixinBase.FiatFormatter = DefaultFiatFormatter(),
        fieldValidator: FieldValidator,
        inputState: MutableStateFlow<InputState<String>> = MutableStateFlow(InputState.empty())
    ): SwapAmountInputMixin.Presentation {
        return RealSwapAmountInputMixin(
            coroutineScope = coroutineScope,
            tokenFlow = tokenFlow,
            emptyAssetTitle = emptyAssetTitle,
            chainRegistry = chainRegistry,
            resourceManager = resourceManager,
            maxActionProvider = maxActionProvider,
            fiatFormatter = fiatFormatter,
            fieldValidator = fieldValidator,
            assetIconProvider = assetIconProvider,
            inputState = inputState
        )
    }
}

private class RealSwapAmountInputMixin(
    coroutineScope: CoroutineScope,
    tokenFlow: Flow<Token?>,
    @StringRes private val emptyAssetTitle: Int,
    private val chainRegistry: ChainRegistry,
    private val resourceManager: ResourceManager,
    maxActionProvider: MaxActionProvider?,
    fiatFormatter: AmountChooserMixinBase.FiatFormatter,
    fieldValidator: FieldValidator,
    private val assetIconProvider: AssetIconProvider,
    inputState: MutableStateFlow<InputState<String>>
) : BaseAmountChooserProvider(
    coroutineScope = coroutineScope,
    tokenFlow = tokenFlow,
    maxActionProvider = maxActionProvider,
    fiatFormatter = fiatFormatter,
    fieldValidator = fieldValidator,
    inputState = inputState
),
    SwapAmountInputMixin.Presentation {

    // The provider keeps the balance of the previous token after a flip or a token switch, so Max is shown only
    // while that balance belongs to the token of this side. Hot, so a new subscriber gets the settled state
    // rather than the null that the token flow emits on start.
    private val maxBalanceOfToken: StateFlow<MaxAvailableBalance?> = combine(
        tokenFlow.map { it?.configuration?.fullId }.distinctUntilChanged(),
        maxActionProvider?.maxAvailableBalance?.onStart<MaxAvailableBalance?> { emit(null) } ?: flowOf(null)
    ) { tokenAssetId, maxBalance ->
        maxBalance?.takeIf { it.chainAsset.fullId == tokenAssetId }
    }.stateIn(coroutineScope, SharingStarted.Eagerly, initialValue = null)

    override val maxAction: AmountChooserMixinBase.MaxAction = TokenBalanceMaxAction(super.maxAction, maxBalanceOfToken)

    override val assetModel: Flow<SwapInputAssetModel> = tokenFlow.map {
        val chainAsset = it?.configuration

        if (chainAsset != null) {
            formatInputAsset(chainAsset)
        } else {
            defaultInputModel()
        }
    }

    private suspend fun formatInputAsset(chainAsset: Chain.Asset): SwapInputAssetModel {
        val chain = chainRegistry.getChain(chainAsset.chainId)

        return SwapInputAssetModel(
            assetIcon = SwapInputAssetModel.SwapAssetIcon.Chosen(assetIconProvider.getAssetIconOrFallback(chainAsset)),
            title = chainAsset.symbol.value,
            subtitleIcon = chain.iconOrFallback(),
            subtitle = chain.name,
            showInput = true,
        )
    }

    private fun defaultInputModel(): SwapInputAssetModel {
        return SwapInputAssetModel(
            assetIcon = SwapInputAssetModel.SwapAssetIcon.NotChosen,
            title = resourceManager.getString(emptyAssetTitle),
            subtitleIcon = null,
            subtitle = resourceManager.getString(R.string.fragment_swap_main_settings_select_token),
            showInput = false,
        )
    }
}

private class TokenBalanceMaxAction(
    baseMaxAction: AmountChooserMixinBase.MaxAction,
    maxBalanceOfToken: Flow<MaxAvailableBalance?>
) : AmountChooserMixinBase.MaxAction {

    // Formatted from the gated balance itself: the base display can still hold the previous token's text for a moment.
    override val display: Flow<String?> = maxBalanceOfToken.map { maxBalance ->
        maxBalance?.let { it.displayedBalance.formatPlanks(it.chainAsset) }
    }

    override val maxClick: Flow<MaxClick?> = combine(
        maxBalanceOfToken,
        baseMaxAction.maxClick
    ) { maxBalance, baseMaxClick ->
        baseMaxClick.takeIf { maxBalance != null }
    }
}
