package io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine

import io.novafoundation.nova.common.data.model.DataPage
import io.novafoundation.nova.common.data.model.PageOffset
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.common.utils.asTokenSymbol
import io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine.TransactionStateMachine.Action
import io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine.TransactionStateMachine.State
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigInteger

class OnNewPageStateProviderTest {

    @Test
    fun indexedPageReplacesOnlyTheMatchingDraftAndKeepsDistinctEvents() {
        val asset = Chain.Asset(
            icon = null,
            id = 0,
            priceId = null,
            chainId = "ethereum",
            symbol = "ETH".asTokenSymbol(),
            precision = 18.asPrecision(),
            buyProviders = emptyMap(),
            sellProviders = emptyMap(),
            staking = emptyList(),
            type = Chain.Asset.Type.EvmNative,
            source = Chain.Asset.Source.DEFAULT,
            name = "Ether"
        )
        val draft = Operation(
            id = "evm:0xaa",
            address = "0xAB",
            type = Operation.Type.Transfer(myAddress = "0xAB", amount = BigInteger.ONE, fiatAmount = null, receiver = "0xcd", sender = "0xAB", fee = null),
            time = 1L,
            chainAsset = asset,
            extrinsicHash = "0xaa",
            status = Operation.Status.COMPLETED
        )
        val otherDrafts = listOf(
            draft.copy(address = "0x01"),
            draft.copy(chainAsset = asset.copy(id = 1)),
            draft.copy(chainAsset = asset.copy(chainId = "base")),
            draft.copy(id = "evm:0xbb", extrinsicHash = "0xbb")
        )
        val firstEvent = draft.copy(id = "event-1", extrinsicHash = "0xAA", address = "0xab")
        val secondEvent = firstEvent.copy(id = "event-2")
        val progress = State.NewPageProgress(
            nextPageOffset = PageOffset.Loadable.PageNumber(2),
            data = otherDrafts + draft,
            allAvailableFilters = emptySet(),
            usedFilters = emptySet()
        )

        for (offset in listOf(PageOffset.FullData, PageOffset.Loadable.PageNumber(3))) {
            val events = listOf(firstEvent, secondEvent)
            val page = Action.NewPage(newPage = DataPage(nextOffset = offset, items = events), loadedWith = emptySet())
            val result = OnNewPageStateProvider.getState(
                action = page,
                state = progress,
                sideEffectListener = {}
            )
            assertEquals(otherDrafts + events, (result as State.WithData).data)
        }
    }
}
