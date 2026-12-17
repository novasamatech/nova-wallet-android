package io.novafoundation.nova.feature_assets.presentation.transaction.detail.swap

import io.novafoundation.nova.feature_swap_api.presentation.model.SwapEntryPoint
import io.novafoundation.nova.common.mixin.api.Retriable
import io.novafoundation.nova.common.mixin.retry.RetryMixin
import io.novafoundation.nova.common.address.AddressIconGenerator
import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.domain.dataOrNull
import io.novafoundation.nova.common.domain.mapLoading
import io.novafoundation.nova.common.utils.CopyValueMixin
import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.utils.formatting.formatDateTime
import io.novafoundation.nova.common.utils.flowOf
import io.novafoundation.nova.common.utils.withSafeLoading
import io.novafoundation.nova.common.view.bottomSheet.description.DescriptionBottomSheetLauncher
import io.novafoundation.nova.common.view.bottomSheet.description.launchNetworkFeeDescription
import io.novafoundation.nova.feature_account_api.data.mappers.mapChainToUi
import io.novafoundation.nova.feature_account_api.presenatation.account.icon.createAccountAddressModel
import io.novafoundation.nova.feature_account_api.presenatation.account.wallet.WalletUiUseCase
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_account_api.presenatation.actions.showAddressActions
import io.novafoundation.nova.feature_account_api.presenatation.chain.getAssetIconOrFallback
import io.novafoundation.nova.feature_assets.R
import io.novafoundation.nova.feature_assets.presentation.AssetsRouter
import io.novafoundation.nova.feature_assets.presentation.model.ChainAssetWithAmountParcelModel
import io.novafoundation.nova.feature_swap_api.domain.model.rateAgainst
import io.novafoundation.nova.feature_swap_api.presentation.formatters.SwapRateFormatter
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapDirectionParcel
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetView
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_swap_api.presentation.view.bottomSheet.description.SwapRateDescriptionMode
import io.novafoundation.nova.feature_swap_api.presentation.view.bottomSheet.description.launchSwapRateDescription
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.feature_wallet_api.domain.ArbitraryTokenUseCase
import io.novafoundation.nova.feature_wallet_api.domain.model.TokenBase
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountSign
import io.novafoundation.nova.feature_wallet_api.presentation.model.fullChainAssetId
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.AmountFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.formatAmountToAmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.AmountConfig
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.assetOrNull
import io.novafoundation.nova.runtime.multiNetwork.getChainOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

class SwapDetailViewModel(
    private val router: AssetsRouter,
    private val addressIconGenerator: AddressIconGenerator,
    private val chainRegistry: ChainRegistry,
    private val externalActions: ExternalActions.Presentation,
    private val arbitraryTokenUseCase: ArbitraryTokenUseCase,
    private val walletUiUseCase: WalletUiUseCase,
    private val swapRateFormatter: SwapRateFormatter,
    private val descriptionBottomSheetLauncher: DescriptionBottomSheetLauncher,
    private val resourceManager: ResourceManager,
    private val assetIconProvider: AssetIconProvider,
    payload: SwapDetailPayload,
    private val amountFormatter: AmountFormatter,
    private val copyValueMixin: CopyValueMixin,
    retryMixinFactory: RetryMixin.Factory,
) : BaseViewModel(),
    ExternalActions by externalActions,
    DescriptionBottomSheetLauncher by descriptionBottomSheetLauncher,
    Retriable {

    private val retryMixin = retryMixinFactory.create(readContext = "asset swap details", onCancel = ::backClicked)

    override val retryEvent = retryMixin.retryEvent

    val operation = payload.operation

    val title = operation.timeMillis.formatDateTime()

    private val tokenIn = historicalTokenFlow(operation.amountIn)

    private val tokenOut = historicalTokenFlow(operation.amountOut)

    val originAddressModelFlow = retryMixin.observe(
        source = {
            flowOf {
                chainRegistry.getChainOrNull(operation.amountIn.assetId.chainId)?.let { chain ->
                    addressIconGenerator.createAccountAddressModel(chain, operation.originAddress)
                }
            }
        },
        transform = { it },
    ).shareInBackground()

    val walletUi = walletUiUseCase.selectedWalletUiFlow()
        .shareInBackground()

    val feeModel = retryMixin.observe(
        source = {
            flowOf {
                historicalToken(operation.amountFee)?.let { token ->
                    amountFormatter.formatAmountToAmountModel(operation.amountFee.amount, token)
                }
            }
        },
        transform = { it.withSafeLoading() },
    ).shareInBackground()

    val assets = combine(tokenIn, tokenOut) { tokenIn, tokenOut ->
        SwapDetailAssetsModel(
            assetIn = tokenIn.dataOrNull?.let { createAssetSwapModel(it, operation.amountIn.amount, income = false) },
            assetOut = tokenOut.dataOrNull?.let { createAssetSwapModel(it, operation.amountOut.amount, income = true) },
        )
    }.shareInBackground()

    val amountModel = amountModelFlow()
        .shareInBackground()

    val rate = combine(tokenIn, tokenOut) { input, output ->
        val tokenIn = input.dataOrNull
        val tokenOut = output.dataOrNull
        if (tokenIn == null || tokenOut == null) return@combine null
        val assetIn = tokenIn.configuration.withAmount(operation.amountIn.amount)
        val assetOut = tokenOut.configuration.withAmount(operation.amountOut.amount)

        val rate = assetIn rateAgainst assetOut

        swapRateFormatter.format(rate, assetIn.chainAsset, assetOut.chainAsset)
    }.shareInBackground()

    fun backClicked() {
        router.back()
    }

    fun transactionHashClicked() = launch {
        val hash = operation.transactionHash ?: return@launch
        val chain = chainRegistry.getChainOrNull(operation.amountIn.assetId.chainId)
        if (chain == null) {
            copyValueMixin.copyValue(hash)
        } else {
            externalActions.showExternalActions(ExternalActions.Type.Extrinsic(hash), chain)
        }
    }

    fun originAddressClicked() = launch {
        val chain = chainRegistry.getChainOrNull(operation.amountIn.assetId.chainId)
        if (chain == null) {
            copyValueMixin.copyValue(operation.originAddress)
        } else {
            externalActions.showAddressActions(operation.originAddress, chain)
        }
    }

    fun rateClicked() {
        descriptionBottomSheetLauncher.launchSwapRateDescription(
            resourceManager = resourceManager,
            mode = SwapRateDescriptionMode.Default,
        )
    }

    fun feeClicked() {
        descriptionBottomSheetLauncher.launchNetworkFeeDescription(resourceManager)
    }

    fun repeatOperationClicked() {
        val amount = if (operation.amountIsAssetIn) operation.amountIn.amount else operation.amountOut.amount
        val direction = if (operation.amountIsAssetIn) SwapDirectionParcel.SPECIFIED_IN else SwapDirectionParcel.SPECIFIED_OUT
        val payload = SwapSettingsPayload.RepeatOperation(
            assetIn = operation.amountIn.assetId,
            assetOut = operation.amountOut.assetId,
            amount = amount,
            direction = direction,
            source = SwapEntryPoint.OPERATION_DETAILS
        )
        router.openSwapTab(payload)
    }

    private fun historicalTokenFlow(parcel: ChainAssetWithAmountParcelModel): Flow<ExtendedLoadingState<TokenBase?>> {
        return retryMixin.observe(
            source = { flowOf { historicalToken(parcel) } },
            transform = { it.withSafeLoading() },
        ).shareInBackground()
    }

    private suspend fun historicalToken(parcel: ChainAssetWithAmountParcelModel): TokenBase? {
        val chainAsset = chainRegistry.assetOrNull(parcel.assetId.fullChainAssetId) ?: return null
        return arbitraryTokenUseCase.historicalToken(chainAsset, operation.timeMillis.milliseconds)
    }

    private suspend fun createAssetSwapModel(
        token: TokenBase,
        amount: Balance,
        income: Boolean
    ): SwapAssetView.Model? {
        val chain = chainRegistry.getChainOrNull(token.configuration.chainId) ?: return null
        return SwapAssetView.Model(
            assetIcon = assetIconProvider.getAssetIconOrFallback(token.configuration),
            amount = amountFormatter.formatAmountToAmountModel(amount, token, AmountConfig(estimatedFiat = true)),
            chainUi = mapChainToUi(chain),
            amountTextColorRes = if (income) R.color.text_positive else R.color.text_primary
        )
    }

    private fun amountModelFlow(): Flow<ExtendedLoadingState<AmountModel?>> {
        return if (operation.amountIsAssetIn) {
            tokenIn.mapLoading { token ->
                token?.let {
                    amountFormatter.formatAmountToAmountModel(
                        operation.amountIn.amount,
                        it,
                        AmountConfig(estimatedFiat = true, tokenAmountSign = AmountSign.NEGATIVE)
                    )
                }
            }
        } else {
            tokenOut.mapLoading { token ->
                token?.let {
                    amountFormatter.formatAmountToAmountModel(
                        operation.amountOut.amount,
                        it,
                        AmountConfig(estimatedFiat = true, tokenAmountSign = AmountSign.POSITIVE)
                    )
                }
            }
        }
    }
}
