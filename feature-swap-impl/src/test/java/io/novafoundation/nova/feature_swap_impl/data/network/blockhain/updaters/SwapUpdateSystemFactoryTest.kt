package io.novafoundation.nova.feature_swap_impl.data.network.blockhain.updaters

import io.novafoundation.nova.core.updater.Updater
import io.novafoundation.nova.feature_account_api.domain.updaters.ChainUpdateScope
import io.novafoundation.nova.feature_swap_api.presentation.state.DEFAULT_SLIPPAGE
import io.novafoundation.nova.feature_swap_api.presentation.state.SwapSettings
import io.novafoundation.nova.feature_swap_api.presentation.state.SwapSettingsState
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.RealSwapSettingsState
import io.novafoundation.nova.feature_wallet_api.domain.updater.AccountInfoUpdater
import io.novafoundation.nova.feature_wallet_api.domain.updater.AccountInfoUpdaterFactory
import io.novafoundation.nova.runtime.ethereum.StorageSharedRequestsBuilder
import io.novafoundation.nova.runtime.ethereum.StorageSharedRequestsBuilderFactory
import io.novafoundation.nova.runtime.ext.ChainGeneses
import io.novafoundation.nova.runtime.ext.ChainIds
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.runtime.RuntimeProvider
import io.novafoundation.nova.runtime.state.SelectedAssetOptionSharedState
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.whenever
import io.novasama.substrate_sdk_android.runtime.RuntimeSnapshot
import io.novasama.substrate_sdk_android.runtime.metadata.RuntimeMetadata
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

class SwapUpdateSystemFactoryTest {

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val storageSharedRequestsBuilderFactory = mock(StorageSharedRequestsBuilderFactory::class.java)

    private val accountInfoUpdaterFactory = mock(AccountInfoUpdaterFactory::class.java)

    private val factory = SwapUpdateSystemFactory(
        chainRegistry = chainRegistry,
        storageSharedRequestsBuilderFactory = storageSharedRequestsBuilderFactory,
        accountInfoUpdaterFactory = accountInfoUpdaterFactory
    )

    private val started = Channel<Unit>(Channel.UNLIMITED)

    private val stopped = Channel<Unit>(Channel.UNLIMITED)

    private val firstSelection = CompletableDeferred<SelectedAssetOptionSharedState<*>>()

    @Test
    fun `paying with ETH does not request a Substrate runtime`() = runTest {
        val ethereum = chain(ChainIds.ETHEREUM, hasSubstrateRuntime = false)
        val settings = SwapSettings(assetIn = asset(ethereum), slippage = DEFAULT_SLIPPAGE)
        val state = mock(SwapSettingsState::class.java)
        whenever(state.selectedOption).thenReturn(flowOf(settings))

        factory.create(state).start().collect()

        verify(chainRegistry).getChain(ethereum.id)
        verify(chainRegistry, never()).getRuntimeProvider(ethereum.id)
        verifyNoInteractions(accountInfoUpdaterFactory, storageSharedRequestsBuilderFactory)
    }

    @Test
    fun `flipping TAO to ETH cancels the TAO subscription and flipping back restores it`() = runTest {
        val bittensor = chain(ChainGeneses.BITTENSOR, hasSubstrateRuntime = true)
        val ethereum = chain(ChainIds.ETHEREUM, hasSubstrateRuntime = false)
        val settings = SwapSettings(assetIn = asset(bittensor), assetOut = asset(ethereum), slippage = DEFAULT_SLIPPAGE)
        val state = RealSwapSettingsState(settings)
        stubSubscription(bittensor)

        val updates = factory.create(state).start().launchIn(backgroundScope)
        started.receive()
        state.flipAssets()
        stopped.receive()
        assertEquals(bittensor.id, firstSelection.await().chainId())

        state.flipAssets()
        started.receive()
        updates.cancelAndJoin()

        verify(chainRegistry, never()).getRuntimeProvider(ethereum.id)
    }

    @Test
    fun `clearing the pay asset cancels updates on an Ethereum compatible Substrate chain`() = runTest {
        val moonbeam = chain(ChainIds.MOONBEAM, hasSubstrateRuntime = true)
        whenever(moonbeam.isEthereumBased).thenReturn(true)
        val settings = SwapSettings(assetIn = asset(moonbeam), slippage = DEFAULT_SLIPPAGE)
        val state = RealSwapSettingsState(settings)
        stubSubscription(moonbeam)

        factory.create(state).start().launchIn(backgroundScope)
        started.receive()
        state.setSwapSettings(settings.copy(assetIn = null))
        stopped.receive()
    }

    private suspend fun stubSubscription(chain: Chain) {
        val provider = mock(RuntimeProvider::class.java)
        val runtime = mock(RuntimeSnapshot::class.java)
        val metadata = mock(RuntimeMetadata::class.java)
        whenever(chainRegistry.getRuntimeProvider(chain.id)).thenReturn(provider)
        whenever(provider.get()).thenReturn(runtime)
        whenever(runtime.metadata).thenReturn(metadata)

        val builder = mock(StorageSharedRequestsBuilder::class.java)
        whenever(storageSharedRequestsBuilderFactory.create(chain.id)).thenReturn(builder)
        val updater = mock(AccountInfoUpdater::class.java)
        val subscription = flow<Updater.SideEffect> {
            started.send(Unit)
            awaitCancellation()
        }.onCompletion { stopped.trySend(Unit) }
        whenever(updater.listenForUpdates(builder, chain)).thenReturn(subscription)
        whenever(accountInfoUpdaterFactory.create(any(), any())).thenAnswer { invocation ->
            firstSelection.complete(invocation.getArgument(1))
            whenever(updater.scope).thenReturn(invocation.getArgument<ChainUpdateScope>(0))
            updater
        }
    }

    private suspend fun chain(id: String, hasSubstrateRuntime: Boolean): Chain {
        val chain = mock(Chain::class.java)
        whenever(chain.id).thenReturn(id)
        whenever(chain.hasSubstrateRuntime).thenReturn(hasSubstrateRuntime)
        whenever(chainRegistry.getChain(id)).thenReturn(chain)
        return chain
    }

    private fun asset(chain: Chain): Chain.Asset {
        val asset = mock(Chain.Asset::class.java)
        val chainId = chain.id
        whenever(asset.chainId).thenReturn(chainId)
        return asset
    }
}
