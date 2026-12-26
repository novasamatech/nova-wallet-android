package io.novafoundation.nova.feature_swap_impl.presentation.common.state

import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.mixin.api.Retriable
import io.novafoundation.nova.common.mixin.retry.RetryMixin
import io.novafoundation.nova.common.utils.flowOf
import io.novafoundation.nova.common.utils.inBackground
import io.novafoundation.nova.common.utils.withSafeLoading
import io.novafoundation.nova.feature_account_api.domain.interfaces.SelectedAccountUseCase
import io.novafoundation.nova.feature_swap_impl.presentation.SwapRouter
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn

@OptIn(ExperimentalCoroutinesApi::class)
internal class SwapBreakdownLoader @Inject constructor(
    private val payload: SwapBreakdownPayload,
    private val operationMapper: SwapOperationPayloadMapper,
    private val historyProvider: SwapHistoryBreakdownProvider,
    private val selectedAccountUseCase: SelectedAccountUseCase,
    retryMixinFactory: RetryMixin.Factory,
    router: SwapRouter,
) : Retriable {

    private val retryMixin = retryMixinFactory.create(
        readContext = "swap breakdown",
        onCancel = router::back,
    )

    override val retryEvent = retryMixin.retryEvent

    fun <T> observe(
        scope: CoroutineScope,
        formatOperation: suspend (SwapState, Long) -> T,
        formatHistory: (SwapHistoryBreakdown?) -> T,
    ): Flow<ExtendedLoadingState<T>> = when (payload) {
        is SwapBreakdownPayload.Operation -> retryMixin.observe(
            source = {
                flowOf {
                    val state = operationMapper.fromPayload(payload.operation, scope)
                    formatOperation(state, payload.operation.metaAccountId)
                }
            },
            transform = { it.withSafeLoading() },
        ).inBackground().shareIn(scope, started = SharingStarted.Lazily, replay = 1)
        is SwapBreakdownPayload.History -> selectedAccountUseCase.selectedMetaAccountFlow()
            .distinctUntilChangedBy { it.id }
            .flatMapLatest { account ->
                retryMixin.observe(
                    source = { historyProvider.observe(account.id, payload.swapId, payload.firstStep, payload.lastStep).map(formatHistory) },
                    transform = { it.withSafeLoading() },
                )
            }
    }
}
