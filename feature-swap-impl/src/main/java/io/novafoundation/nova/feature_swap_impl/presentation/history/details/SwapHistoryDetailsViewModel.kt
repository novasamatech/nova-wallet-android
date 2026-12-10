package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.common.mixin.api.Retriable
import io.novafoundation.nova.common.mixin.retry.RetryMixin
import io.novafoundation.nova.common.utils.CopyValueMixin
import io.novafoundation.nova.common.utils.launchUnit
import io.novafoundation.nova.common.utils.withSafeLoading
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest

@OptIn(ExperimentalCoroutinesApi::class)
class SwapHistoryDetailsViewModel internal constructor(
    private val router: SwapRouter,
    private val externalActions: ExternalActions.Presentation,
    private val copyValueMixin: CopyValueMixin,
    payload: SwapHistoryDetailsPayload,
    selectedAccountUseCase: SelectedAccountUseCase,
    detailsProvider: SwapHistoryDetailsProvider,
    retryMixinFactory: RetryMixin.Factory,
) : BaseViewModel(), ExternalActions by externalActions, Retriable {

    private val retryMixin = retryMixinFactory.create(
        readContext = "swap history details",
        onCancel = ::backClicked,
    )

    override val retryEvent = retryMixin.retryEvent

    val details = selectedAccountUseCase.selectedMetaAccountFlow()
        .distinctUntilChangedBy { it.id }
        .flatMapLatest { account ->
            retryMixin.observe(
                source = { detailsProvider.observeDetails(account.id, payload.swapId) },
                transform = { it.withSafeLoading() },
            )
        }.shareWhileSubscribed()

    fun backClicked() {
        router.back()
    }

    fun supportClicked(support: SwapHistoryDetailsModel.Support) {
        externalActions.showBrowser(support.url)
    }

    fun rowClicked(action: SwapHistoryDetailsModel.Action) = launchUnit {
        when (action) {
            is SwapHistoryDetailsModel.Action.Copy -> {
                copyValueMixin.copyValue(action.value)
            }
            is SwapHistoryDetailsModel.Action.External -> {
                externalActions.showExternalActions(action.type, action.chain)
            }
        }
    }
}
