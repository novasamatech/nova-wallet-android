package io.novafoundation.nova.feature_swap_impl.presentation.main

import io.novafoundation.nova.feature_swap_api.presentation.state.SwapSettings
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapPayload

internal sealed class SwapFeeSnapshotState {

    object NotReady : SwapFeeSnapshotState()

    object Stale : SwapFeeSnapshotState()

    class Ready(val payload: SwapPayload) : SwapFeeSnapshotState()
}

internal fun currentSwapFeeSnapshot(
    quoteState: QuotingState,
    snapshot: SwapFeeSnapshot?,
    settings: SwapSettings,
    metaAccountId: Long,
    feeLoaded: Boolean,
): SwapFeeSnapshotState {
    val quote = when (quoteState) {
        is QuotingState.Loaded -> quoteState
        QuotingState.Default, QuotingState.Loading, is QuotingState.Error, is QuotingState.PayLimit -> return SwapFeeSnapshotState.NotReady
    }
    if (snapshot == null) return SwapFeeSnapshotState.NotReady
    if (!snapshot.matchesInputs(settings, metaAccountId) || !snapshot.matchesQuote(quote)) return SwapFeeSnapshotState.Stale
    if (!feeLoaded) return SwapFeeSnapshotState.NotReady

    return SwapFeeSnapshotState.Ready(snapshot.toSwapPayload(metaAccountId))
}
