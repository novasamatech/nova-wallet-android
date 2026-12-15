package io.novafoundation.nova.feature_swap_impl.domain.swap

sealed interface ExternalSwapHistoryState {

    data object Creating : ExternalSwapHistoryState

    data object CreationPending : ExternalSwapHistoryState

    data class Created(val execution: ExternalSwapExecution) : ExternalSwapHistoryState
}
