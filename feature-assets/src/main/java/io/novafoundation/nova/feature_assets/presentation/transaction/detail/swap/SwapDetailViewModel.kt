package io.novafoundation.nova.feature_assets.presentation.transaction.detail.swap

import io.novafoundation.nova.common.address.AddressIconGenerator
import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.common.domain.dataOrNull
import io.novafoundation.nova.common.domain.onError
import io.novafoundation.nova.common.mixin.retry.RetryMixin
import io.novafoundation.nova.common.mixin.api.Retriable
import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.CopyValueMixin
import io.novafoundation.nova.common.utils.flowOf
import io.novafoundation.nova.common.utils.formatting.formatDateTime
import io.novafoundation.nova.common.utils.inBackground
import io.novafoundation.nova.common.utils.launchUnit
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
import io.novafoundation.nova.feature_assets.presentation.model.OperationParcelizeModel
import io.novafoundation.nova.feature_swap_api.domain.model.rateAgainst
import io.novafoundation.nova.feature_swap_api.presentation.formatters.SwapRateFormatter
import io.novafoundation.nova.feature_swap_api.presentation.history.SwapHistoryDetailsModel
import io.novafoundation.nova.feature_swap_api.presentation.history.SwapHistoryDetailsProvider
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapDirectionParcel
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapEntryPoint
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_swap_api.presentation.view.bottomSheet.description.SwapRateDescriptionMode
import io.novafoundation.nova.feature_swap_api.presentation.view.bottomSheet.description.launchSwapRateDescription
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.feature_wallet_api.domain.ArbitraryTokenUseCase
import io.novafoundation.nova.feature_wallet_api.domain.model.TokenBase
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.AmountFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.formatAmountToAmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.AmountConfig
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountSign
import io.novafoundation.nova.feature_wallet_api.presentation.model.fullChainAssetId
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetView
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.assetOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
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
    private val payload: SwapDetailPayload,
    private val amountFormatter: AmountFormatter,
    private val detailsProvider: SwapHistoryDetailsProvider,
    private val copyValueMixin: CopyValueMixin,
    retryMixinFactory: RetryMixin.Factory,
) : BaseViewModel(),
    ExternalActions by externalActions,
    DescriptionBottomSheetLauncher by descriptionBottomSheetLauncher,
    Retriable {

    private val retryMixin = retryMixinFactory.create(
        readContext = "swap details",
        onCancel = router::back,
    )

    override val retryEvent = retryMixin.retryEvent

    val details = retryMixin.observe(
        source = {
            when (payload) {
                is SwapDetailPayload.Indexed -> indexedDetails(payload.operation)
                is SwapDetailPayload.Saved -> detailsProvider.observeDetails(payload.metaAccountId, payload.operationId).map { it?.toScreenModel() }
            }
        },
        transform = { it.withSafeLoading() },
    ).shareWhileSubscribed()

    private fun SwapHistoryDetailsModel.toScreenModel() = SwapDetailModel(
        title = resourceManager.getString(R.string.fragment_swap_main_settings_details_title),
        status = status,
        amount = amount,
        assetIn = assets?.assetIn,
        assetOut = assets?.assetOut,
        message = message,
        rows = rows,
        button = support?.let { SwapDetailModel.Button(it.label) { externalActions.showBrowser(it.url) } },
    )

    private fun indexedDetails(operation: OperationParcelizeModel.Swap): Flow<SwapDetailModel> {
        val initial = SwapDetailModel(
            title = operation.timeMillis.formatDateTime(),
            status = resourceManager.getString(operation.statusAppearance.labelRes),
            statusAppearance = operation.statusAppearance,
            hash = operation.transactionHash,
            button = SwapDetailModel.Button(R.string.swap_repeat_operation) { repeatOperation(operation) },
        )
        val input = assetSide(operation.amountIn, operation.timeMillis, income = false, showTotal = operation.amountIsAssetIn)
        val output = assetSide(operation.amountOut, operation.timeMillis, income = true, showTotal = !operation.amountIsAssetIn)
        val fee = flowOf {
            historicalToken(operation.amountFee, operation.timeMillis)?.let { token ->
                amountFormatter.formatAmountToAmountModel(operation.amountFee.amount, token)
            }
        }.withSafeLoading()
        val address = flowOf {
            val chain = chainRegistry.getChain(operation.amountIn.assetId.chainId)
            addressIconGenerator.createAccountAddressModel(chain, operation.originAddress)
        }.optionalField()
        val wallet = walletUiUseCase.selectedWalletUiFlow().optionalField()

        return combine(input, output, fee, address, wallet) { pay, receive, feeState, account, walletModel ->
            val rate = if (pay != null && receive != null) {
                val assetIn = pay.token.configuration.withAmount(operation.amountIn.amount)
                val assetOut = receive.token.configuration.withAmount(operation.amountOut.amount)
                swapRateFormatter.format(assetIn rateAgainst assetOut, assetIn.chainAsset, assetOut.chainAsset)
            } else {
                null
            }

            initial.copy(
                assetIn = pay?.asset,
                assetOut = receive?.asset,
                amount = if (operation.amountIsAssetIn) pay?.total else receive?.total,
                fee = feeState,
                rate = rate,
                wallet = walletModel,
                address = account,
            )
        }.inBackground()
    }

    private class AssetSide(val token: TokenBase, val asset: SwapAssetView.Model, val total: AmountModel?)

    private fun assetSide(parcel: ChainAssetWithAmountParcelModel, timeMillis: Long, income: Boolean, showTotal: Boolean) = flowOf {
        val token = historicalToken(parcel, timeMillis) ?: return@flowOf null
        val sign = if (income) AmountSign.POSITIVE else AmountSign.NEGATIVE
        val total = if (showTotal) {
            amountFormatter.formatAmountToAmountModel(parcel.amount, token, AmountConfig(estimatedFiat = true, tokenAmountSign = sign))
        } else {
            null
        }
        AssetSide(token, createAssetSwapModel(token, parcel.amount, income), total)
    }.optionalField()

    private fun <T> Flow<T>.optionalField(): Flow<T?> = withSafeLoading().onError(retryMixin::reportError).map { it.dataOrNull }

    fun backClicked() {
        router.back()
    }

    fun transactionHashClicked() = launch {
        when (payload) {
            is SwapDetailPayload.Indexed -> {
                val operation = payload.operation
                val hash = operation.transactionHash ?: return@launch
                val chain = chainRegistry.getChain(operation.amountIn.assetId.chainId)
                externalActions.showExternalActions(ExternalActions.Type.Extrinsic(hash), chain)
            }
            is SwapDetailPayload.Saved -> Unit
        }
    }

    fun originAddressClicked() = launch {
        when (payload) {
            is SwapDetailPayload.Indexed -> {
                val operation = payload.operation
                externalActions.showAddressActions(operation.originAddress, chainRegistry.getChain(operation.amountIn.assetId.chainId))
            }
            is SwapDetailPayload.Saved -> Unit
        }
    }

    fun rateClicked() {
        descriptionBottomSheetLauncher.launchSwapRateDescription(resourceManager, SwapRateDescriptionMode.Default)
    }

    fun feeClicked() {
        descriptionBottomSheetLauncher.launchNetworkFeeDescription(resourceManager)
    }

    private fun repeatOperation(operation: OperationParcelizeModel.Swap) {
        val amount = if (operation.amountIsAssetIn) operation.amountIn.amount else operation.amountOut.amount
        val direction = if (operation.amountIsAssetIn) SwapDirectionParcel.SPECIFIED_IN else SwapDirectionParcel.SPECIFIED_OUT
        val settings = SwapSettingsPayload.RepeatOperation(
            assetIn = operation.amountIn.assetId,
            assetOut = operation.amountOut.assetId,
            amount = amount,
            direction = direction,
            source = SwapEntryPoint.OPERATION_DETAILS,
        )
        router.openSwapTab(settings)
    }

    fun rowClicked(action: SwapHistoryDetailsModel.Action) = launchUnit {
        when (action) {
            is SwapHistoryDetailsModel.Action.Copy -> copyValueMixin.copyValue(action.value)
            is SwapHistoryDetailsModel.Action.External -> externalActions.showExternalActions(action.type, action.chain)
        }
    }

    private suspend fun historicalToken(parcel: ChainAssetWithAmountParcelModel, timeMillis: Long): TokenBase? {
        val chainAsset = chainRegistry.assetOrNull(parcel.assetId.fullChainAssetId) ?: return null
        return arbitraryTokenUseCase.historicalToken(chainAsset, timeMillis.milliseconds)
    }

    private suspend fun createAssetSwapModel(token: TokenBase, amount: Balance, income: Boolean): SwapAssetView.Model {
        return SwapAssetView.Model(
            assetIcon = assetIconProvider.getAssetIconOrFallback(token.configuration),
            amount = amountFormatter.formatAmountToAmountModel(amount, token, AmountConfig(estimatedFiat = true)),
            chainUi = mapChainToUi(chainRegistry.getChain(token.configuration.chainId)),
            amountTextColorRes = if (income) R.color.text_positive else R.color.text_primary,
        )
    }
}
