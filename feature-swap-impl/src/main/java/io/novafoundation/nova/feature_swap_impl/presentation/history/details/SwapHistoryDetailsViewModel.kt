package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.common.domain.dataOrNull
import io.novafoundation.nova.common.mixin.api.Retriable
import io.novafoundation.nova.common.mixin.retry.RetryMixin
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.CopyValueMixin
import io.novafoundation.nova.common.utils.launchUnit
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.common.utils.withSafeLoading
import io.novafoundation.nova.common.view.bottomSheet.description.DescriptionBottomSheetLauncher
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_api.presentation.view.bottomSheet.description.launchSwapRateDescription
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapBreakdownPayload
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapContinuationLoader
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest

@OptIn(ExperimentalCoroutinesApi::class)
class SwapHistoryDetailsViewModel internal constructor(
    private val router: SwapRouter,
    private val externalActions: ExternalActions.Presentation,
    private val copyValueMixin: CopyValueMixin,
    private val payload: SwapHistoryDetailsPayload,
    private val selectedAccountUseCase: SelectedAccountUseCase,
    detailsProvider: SwapHistoryDetailsProvider,
    retryMixinFactory: RetryMixin.Factory,
    private val continuationLoader: SwapContinuationLoader,
    private val resourceManager: ResourceManager,
    private val descriptionBottomSheetLauncher: DescriptionBottomSheetLauncher,
) : BaseViewModel(),
    ExternalActions by externalActions,
    DescriptionBottomSheetLauncher by descriptionBottomSheetLauncher,
    Retriable {

    private val retryMixin = retryMixinFactory.create(
        readContext = "swap history details",
        onCancel = ::backClicked,
    )

    private val loadingAction = MutableStateFlow(false)

    private var leaving = false

    val actionInProgress = loadingAction.asStateFlow()

    override val retryEvent = retryMixin.retryEvent

    val details = selectedAccountUseCase.selectedMetaAccountFlow()
        .distinctUntilChangedBy { it.id }
        .flatMapLatest { account ->
            retryMixin.observe(
                source = { detailsProvider.observeDetails(account.id, payload.swapId) },
                transform = { it.withSafeLoading() },
            )
        }.shareWhileSubscribed()

    fun screenResumed() {
        leaving = false
    }

    fun backClicked() {
        leaving = true
        router.back()
    }

    fun actionClicked(action: SwapHistoryDetailsModel.Button) = launchUnit {
        if (leaving || loadingAction.value) return@launchUnit
        if (details.replayCache.lastOrNull()?.dataOrNull?.button != action) return@launchUnit
        loadingAction.value = true
        val result = try {
            runCatchingCancellable {
                if (selectedAccountUseCase.selectedMetaAccountFlow().first().id == action.id.metaAccountId) {
                    performAction(action)
                }
            }
        } finally {
            loadingAction.value = false
        }
        if (!leaving && selectedAccountUseCase.selectedMetaAccountFlow().first().id == action.id.metaAccountId) {
            result.onFailure(::showError)
        }
    }

    private suspend fun performAction(action: SwapHistoryDetailsModel.Button) {
        when (action) {
            is SwapHistoryDetailsModel.Button.Continue -> {
                val payload = continuationLoader.load(action.id, this).getOrThrow()
                if (leaving || selectedAccountUseCase.selectedMetaAccountFlow().first().id != action.id.metaAccountId) return
                if (details.replayCache.lastOrNull()?.dataOrNull?.button != action) return
                leaving = true
                router.openSwapConfirmation(payload)
            }
            is SwapHistoryDetailsModel.Button.Repeat -> {
                leaving = true
                router.repeatFromHistory(action.payload)
            }
        }
    }

    fun rateClicked(rate: SwapHistoryDetailsModel.Rate) {
        launchSwapRateDescription(resourceManager, rate.description)
    }

    fun remainingRouteClicked() {
        val card = details.replayCache.lastOrNull()?.dataOrNull?.continuation ?: return
        if (leaving || loadingAction.value) return

        router.openSwapRoute(SwapBreakdownPayload.History(swapId = payload.swapId, firstStep = card.firstStep))
    }

    fun remainingFeeClicked() {
        val card = details.replayCache.lastOrNull()?.dataOrNull?.continuation ?: return
        if (leaving || loadingAction.value || card.fee == null) return

        router.openSwapFee(SwapBreakdownPayload.History(swapId = payload.swapId, firstStep = card.firstStep))
    }

    fun partRouteClicked(route: SwapBreakdownPayload.History) {
        val model = details.replayCache.lastOrNull()?.dataOrNull ?: return
        if (leaving || loadingAction.value || model.parts.none { it.breakdown == route }) return
        router.openSwapRoute(route)
    }

    fun routeClicked() {
        if (leaving || loadingAction.value || details.replayCache.lastOrNull()?.dataOrNull == null) return
        router.openSwapRoute(SwapBreakdownPayload.History(swapId = payload.swapId))
    }

    fun networkFeeClicked() {
        if (leaving || loadingAction.value || details.replayCache.lastOrNull()?.dataOrNull?.fee == null) return
        router.openSwapFee(SwapBreakdownPayload.History(swapId = payload.swapId))
    }

    fun supportClicked(support: SwapHistoryDetailsModel.Support) {
        externalActions.showBrowser(support.url)
    }

    fun rowClicked(action: SwapHistoryDetailsModel.Action) = launchUnit {
        when (action) {
            is SwapHistoryDetailsModel.Action.CopyExchangeId -> copyValueMixin.copyValue(action.value)
            is SwapHistoryDetailsModel.Action.Info -> {
                launchDescriptionBottomSheet(resourceManager.getString(action.title), action.value)
            }
            is SwapHistoryDetailsModel.Action.External -> {
                externalActions.showExternalActions(action.type, action.chain)
            }
        }
    }
}
