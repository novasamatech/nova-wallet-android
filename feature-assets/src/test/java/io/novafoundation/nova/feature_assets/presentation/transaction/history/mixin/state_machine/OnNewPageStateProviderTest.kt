package io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine

import io.novafoundation.nova.common.data.model.DataPage
import io.novafoundation.nova.common.data.model.PageOffset
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.common.utils.asTokenSymbol
import io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine.TransactionStateMachine.Action
import io.novafoundation.nova.feature_assets.presentation.transaction.history.mixin.state_machine.TransactionStateMachine.State
import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal
import io.novafoundation.nova.core_db.model.operation.OperationJoin
import io.novafoundation.nova.core_db.model.operation.TransferTypeJoin
import io.novafoundation.nova.feature_assets.data.mappers.mapOperationLocalToOperation
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation
import org.mockito.Mockito.mock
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
        val draft = operation(id = "evm:0xaa", hash = "0xaa", asset = asset)
        // The indexer uses the bare hash as an id too, so an earlier indexed event must survive.
        val indexedEarlier = operation(id = "0xaa", hash = "0xaa", asset = asset)
        val otherDrafts = listOf(
            draft.copy(address = "0x01"),
            draft.copy(chainAsset = asset.copy(id = 1)),
            draft.copy(chainAsset = asset.copy(chainId = "base")),
            operation(id = "evm:0xbb", hash = "0xbb", asset = asset),
            indexedEarlier
        )
        val firstEvent = indexedEarlier.copy(id = "event-1", extrinsicHash = "0xAA", address = "0xab")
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

    private fun operation(id: String, hash: String, asset: Chain.Asset): Operation {
        val assetId = AssetAndChainId(chainId = asset.chainId, assetId = asset.id)
        val saved = OperationJoin(
            base = OperationBaseLocal(
                id = id,
                address = "0xAB",
                assetId = assetId,
                time = 1L,
                status = OperationBaseLocal.Status.COMPLETED,
                source = OperationBaseLocal.Source.APP,
                hash = hash,
            ),
            transfer = TransferTypeJoin(amount = BigInteger.ONE, sender = "0xAB", receiver = "0xcd", fee = null),
            directReward = null,
            poolReward = null,
            swap = null,
            extrinsic = null,
        )
        val chain = mock(Chain::class.java)
        return requireNotNull(mapOperationLocalToOperation(saved, asset, chain, coinRate = null))
    }
}
