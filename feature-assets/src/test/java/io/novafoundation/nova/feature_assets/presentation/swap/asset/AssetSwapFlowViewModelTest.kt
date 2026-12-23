package io.novafoundation.nova.feature_assets.presentation.swap.asset

import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.images.Icon
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.LightMetaAccount.Type
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.presenatation.mixin.addAccountChooser.AddAccountLauncherMixin
import io.novafoundation.nova.feature_account_api.presenatation.mixin.addAccountChooser.AddAccountLauncherPresentationFactory
import io.novafoundation.nova.feature_assets.R
import io.novafoundation.nova.feature_assets.domain.swap.SwapNetworkSelectionRepository
import io.novafoundation.nova.feature_assets.domain.swap.SwapTokenSelectionData
import io.novafoundation.nova.feature_assets.domain.swap.SwapTokenSelectionInteractor
import io.novafoundation.nova.feature_assets.presentation.AssetsRouter
import io.novafoundation.nova.feature_swap_api.presentation.navigation.SwapTokenSelectionCommunicator
import io.novafoundation.nova.feature_wallet_api.presentation.model.fullChainAssetId
import io.novafoundation.nova.feature_wallet_api.presentation.model.toAssetPayload
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.argThat
import io.novafoundation.nova.test_shared.eq as eqAsset
import io.novafoundation.nova.test_shared.whenever
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.verifyNoMoreInteractions

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class AssetSwapFlowViewModelTest(private val selectingPay: Boolean) {

    companion object {

        @JvmStatic
        @Parameterized.Parameters(name = "selectingPay={0}")
        fun sides() = listOf(true, false)
    }

    private val dispatcher = UnconfinedTestDispatcher()

    private val id = FullChainAssetId(chainId = "ethereum", assetId = 1)

    private val opposite = FullChainAssetId(chainId = "asset-hub", assetId = 0)

    private val previous = FullChainAssetId(chainId = "ethereum", assetId = 0)

    private val request = SwapTokenSelectionCommunicator.Request(
        requestId = "picker",
        selectingPay = selectingPay,
        oppositeAsset = opposite.toAssetPayload(),
        selectedAsset = previous.toAssetPayload(),
        metaAccountId = 42L,
    )

    private val chain = mock(Chain::class.java)

    private val otherChain = mock(Chain::class.java)

    private val asset = mock(Chain.Asset::class.java)

    private val available = selectionData(regionRestricted = emptySet())

    private val restricted = selectionData(regionRestricted = setOf(id))

    private val catalogue = MutableStateFlow(available)

    private val wallet = walletWithAccount(present = false)

    private val selectedWallet = MutableStateFlow(wallet)

    private val accountRepository = mock(AccountRepository::class.java)

    private val interactor = mock(SwapTokenSelectionInteractor::class.java)

    private val formatter = mock(SwapTokenSelectionFormatter::class.java)

    private val availableRow = mock(SwapTokenRow::class.java)

    private val restrictedRow = mock(SwapTokenRow::class.java)

    private val updatedRow = mock(SwapTokenRow::class.java)

    private val networkSelectionRepository = mock(SwapNetworkSelectionRepository::class.java)

    private val savedNetworks = MutableStateFlow<Set<ChainId>>(emptySet())

    private val router = mock(AssetsRouter::class.java)

    private val analyticsService = mock(AnalyticsService::class.java)

    private val resources = mock(ResourceManager::class.java)

    private val creatingAccount = MutableStateFlow(false)

    private lateinit var accountError: (String) -> Unit

    private val launcherFactory = mock(AddAccountLauncherPresentationFactory::class.java)

    private val launcher = mock(AddAccountLauncherMixin.Presentation::class.java)

    private val communicator = mock(SwapTokenSelectionCommunicator::class.java)

    private lateinit var viewModel: AssetSwapFlowViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()
            override fun isMainThread() = true
        })
        whenever(chain.id).thenReturn(id.chainId)
        whenever(chain.name).thenReturn("Ethereum")
        whenever(otherChain.id).thenReturn(opposite.chainId)
        whenever(otherChain.name).thenReturn("Asset Hub")
        whenever(asset.chainId).thenReturn(id.chainId)
        whenever(asset.id).thenReturn(id.assetId)
        whenever(asset.symbol).thenReturn(TokenSymbol("USDC"))
        whenever(availableRow.id).thenReturn(id)
        whenever(accountRepository.selectedMetaAccountFlow()).thenReturn(selectedWallet)
        whenever(launcher.creatingAccount).thenReturn(creatingAccount)
        whenever(launcherFactory.create(any(), any())).thenAnswer {
            accountError = it.getArgument(1)
            launcher
        }
        whenever(interactor.observe(eq(42L), eq(opposite), eq(selectingPay), any())).thenReturn(catalogue)
        whenever(interactor.asset(available, id)).thenReturn(asset)
        whenever(interactor.networkChips(any(), any())).thenAnswer { it.getArgument<List<Chain>>(0) }
        for (selected in listOf(true, false)) {
            whenever(formatter.network(any(), eq(selected))).thenAnswer {
                val network = it.getArgument<Chain>(0)
                SwapNetworkFilter(
                    chainId = network.id,
                    title = network.name,
                    icon = Icon.FromDrawableRes(0),
                    selected = selected
                )
            }
        }
        whenever(formatter.tokens(any(), any(), any(), any())).thenAnswer {
            val data = it.getArgument<SwapTokenSelectionData>(1)
            val current = it.getArgument<MetaAccount>(3)
            when {
                data === restricted -> listOf(restrictedRow)
                current === wallet -> listOf(availableRow)
                else -> listOf(updatedRow)
            }
        }
        whenever(networkSelectionRepository.savedNetworks()).thenReturn(savedNetworks)
        whenever(resources.getString(R.string.swap_select_pay_title)).thenReturn("Pay")
        whenever(resources.getString(R.string.swap_select_receive_title)).thenReturn("Receive")
        whenever(resources.getString(R.string.common_all)).thenReturn("All")
        whenever(resources.getString(R.string.select_network_title)).thenReturn("Networks")
        whenever(resources.getString(R.string.swap_select_unavailable)).thenReturn("Unavailable")
        whenever(resources.getString(R.string.swap_region_unavailable)).thenReturn("Restricted region")
    }

    @After
    fun tearDown() {
        if (::viewModel.isInitialized) runBlocking { viewModel.viewModelScope.coroutineContext.job.cancelAndJoin() }
        ArchTaskExecutor.getInstance().setDelegate(null)
        Dispatchers.resetMain()
    }

    @Test
    fun `Done without edits preserves All and saved networks`() = runBlocking {
        savedNetworks.value = setOf(id.chainId, opposite.chainId, "unavailable")
        openPicker()

        viewModel.saveNetworks(networkChanges())

        assertNetworkFilter(emptySet())
        verify(networkSelectionRepository, never()).updateNetworks(any(), any())
        verify(analyticsService, never()).track(argThat { it is AnalyticsEvent.SwapNetworkFilterChanged && it.properties["source"] == "networks_sheet" })
    }

    @Test
    fun `Done without edits preserves an active chip`() = runBlocking {
        savedNetworks.value = setOf(id.chainId, opposite.chainId)
        openPicker()
        selectNetwork(id.chainId)

        viewModel.saveNetworks(networkChanges())

        assertNetworkFilter(setOf(id.chainId))
        verify(networkSelectionRepository, never()).updateNetworks(any(), any())
        verify(analyticsService, never()).track(argThat { it is AnalyticsEvent.SwapNetworkFilterChanged && it.properties["source"] == "networks_sheet" })
    }

    @Test
    fun `adding a network in the sheet preserves a chip selection and unchecking it updates both views`() = runBlocking {
        openPicker()
        val active = selectNetwork(id.chainId)
        val sheet = SwapNetworkSelectionState(active.networks)
        sheet.toggle(opposite.chainId)
        viewModel.saveNetworks(sheet.changes)

        val both = assertNetworkFilter(setOf(id.chainId, opposite.chainId))
        verify(networkSelectionRepository).updateNetworks(added = setOf(opposite.chainId), removed = emptySet())

        val reopened = SwapNetworkSelectionState(both.networks)
        reopened.toggle(id.chainId)
        viewModel.saveNetworks(reopened.changes)
        assertNetworkFilter(setOf(opposite.chainId))
        verify(networkSelectionRepository).updateNetworks(added = emptySet(), removed = setOf(id.chainId))
    }

    @Test
    fun `successive sheet selections accumulate without activating previously saved networks`() = runBlocking {
        savedNetworks.value = setOf(opposite.chainId, "unavailable")
        openPicker()
        val first = SwapNetworkSelectionState(assertNetworkFilter(emptySet()).networks)
        first.toggle(id.chainId)
        viewModel.saveNetworks(first.changes)

        val second = SwapNetworkSelectionState(assertNetworkFilter(setOf(id.chainId)).networks)
        second.toggle(opposite.chainId)
        viewModel.saveNetworks(second.changes)
        val both = assertNetworkFilter(setOf(id.chainId, opposite.chainId))

        viewModel.chipClicked(both.chips.filterIsInstance<SwapNetworkChip.Network>().first { it.network.chainId == id.chainId })
        val remaining = assertNetworkFilter(setOf(opposite.chainId))
        viewModel.chipClicked(remaining.chips.filterIsInstance<SwapNetworkChip.All>().single())
        assertNetworkFilter(emptySet())
        verify(networkSelectionRepository, times(2)).updateNetworks(any(), any())
    }

    @Test
    fun `All and chip toggles update the sheet without editing saved shortcuts`() = runBlocking {
        savedNetworks.value = setOf(id.chainId, opposite.chainId)
        openPicker()
        val active = selectNetwork(id.chainId)
        viewModel.chipClicked(active.chips.filterIsInstance<SwapNetworkChip.All>().single())

        val cleared = assertNetworkFilter(emptySet())
        val sheet = SwapNetworkSelectionState(cleared.networks)
        viewModel.saveNetworks(sheet.changes)
        verify(networkSelectionRepository, never()).updateNetworks(any(), any())
    }

    @Test
    fun `unticking the last active network in the sheet restores All`() = runBlocking {
        savedNetworks.value = setOf(id.chainId, opposite.chainId)
        openPicker()
        val active = selectNetwork(id.chainId)

        val sheet = SwapNetworkSelectionState(active.networks)
        sheet.toggle(id.chainId)
        viewModel.saveNetworks(sheet.changes)

        assertNetworkFilter(emptySet())
        verify(networkSelectionRepository).updateNetworks(added = emptySet(), removed = setOf(id.chainId))
    }

    @Test
    fun `chip filter changes emit once and repeated All stays silent`() = runBlocking {
        openPicker()
        val all = SwapNetworkChip.All(title = "All", selected = true)
        viewModel.chipClicked(all)
        verifyNoInteractions(analyticsService)

        selectNetwork(id.chainId)
        verifyFilterEvent(source = "chip", mode = "filtered")
        clearInvocations(analyticsService)
        viewModel.chipClicked(all)
        viewModel.chipClicked(all)

        verifyFilterEvent(source = "chip", mode = "all")
        verifyNoMoreInteractions(analyticsService)
    }

    @Test
    fun `sheet changes emit only when the active filter changes`() = runBlocking {
        openPicker()

        viewModel.saveNetworks(networkChanges(added = setOf(id.chainId)))
        verifyFilterEvent(source = "networks_sheet", mode = "filtered")
        clearInvocations(analyticsService)
        viewModel.saveNetworks(networkChanges(removed = setOf(opposite.chainId)))
        viewModel.saveNetworks(networkChanges())
        viewModel.saveNetworks(networkChanges(added = setOf(id.chainId)))
        verifyNoInteractions(analyticsService)

        viewModel.saveNetworks(networkChanges(removed = setOf(id.chainId)))
        verifyFilterEvent(source = "networks_sheet", mode = "all")
        verifyNoMoreInteractions(analyticsService)
    }

    @Test
    fun `each failed picker load emits once across rebinding and retry`() = runBlocking {
        whenever(interactor.observe(eq(42L), eq(opposite), eq(selectingPay), any())).thenReturn(
            flow { throw IOException("offline") }
        )
        createViewModel()
        withTimeout(5_000) { viewModel.screen.first { it.failed } }
        viewModel.screen.first { it.failed }
        verifyPickerFailure(reason = "network_error")
        clearInvocations(analyticsService)
        val retryTracked = CompletableDeferred<Unit>()
        doAnswer {
            retryTracked.complete(Unit)
            null
        }.`when`(analyticsService).track(any())

        viewModel.retry()
        withTimeout(5_000) { retryTracked.await() }

        verifyPickerFailure(reason = "network_error")
        verifyNoMoreInteractions(analyticsService)
    }

    @Test
    fun `unknown picker errors use a closed reason and successful retry stays silent`() = runBlocking {
        var attempts = 0
        whenever(interactor.observe(eq(42L), eq(opposite), eq(selectingPay), any())).thenReturn(
            flow {
                if (attempts++ == 0) throw IllegalStateException("private detail")
                emit(available)
            }
        )
        createViewModel()
        withTimeout(5_000) { viewModel.screen.first { it.failed } }
        verifyPickerFailure(reason = "unknown")
        clearInvocations(analyticsService)

        viewModel.retry()
        withTimeout(5_000) { viewModel.screen.first { availableRow in it.items } }

        verifyNoInteractions(analyticsService)
    }

    @Test
    fun `successful partial catalogue updates and close stay silent`() = runBlocking {
        openPicker()
        val partialCatalogue = available.copyForNetworkTest()
        catalogue.value = partialCatalogue
        val screen = withTimeout(5_000) {
            viewModel.screen.first { availableRow in it.items && it.networks.size == 1 }
        }
        assertEquals(id.chainId, screen.networks.single().chainId)
        verify(formatter).tokens(emptyMap(), partialCatalogue, previous, wallet)
        viewModel.close()

        verifyNoInteractions(analyticsService)
    }

    @Test
    fun `cancelled load emits no picker failure`() = runBlocking {
        val loading = CompletableDeferred<Unit>()
        whenever(interactor.observe(eq(42L), eq(opposite), eq(selectingPay), any())).thenReturn(
            flow {
                loading.complete(Unit)
                awaitCancellation()
            }
        )
        createViewModel()
        withTimeout(5_000) { loading.await() }
        viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()

        verifyNoInteractions(analyticsService)
    }

    @Test
    fun `error from the previous wallet emits no picker failure`() = runBlocking {
        selectedWallet.value = walletWithAccount(present = true, walletId = 43L)
        whenever(interactor.observe(eq(42L), eq(opposite), eq(selectingPay), any())).thenReturn(
            flow { throw IOException("offline") }
        )
        createViewModel()
        withTimeout(5_000) { viewModel.screen.first { it.failed } }

        verifyNoInteractions(analyticsService)
    }

    @Test
    fun `tap on a previously available token explains the current region restriction and keeps the picker open`() = runBlocking {
        openPicker()
        catalogue.value = restricted
        withTimeout(5_000) { viewModel.screen.first { restrictedRow in it.items } }
        assertNull(viewModel.errorWithTitleLiveData.value)

        viewModel.select(availableRow.id)

        assertEquals("Unavailable" to "Restricted region", viewModel.errorWithTitleLiveData.value?.peekContent())
        verifyNoInteractions(communicator, router, launcher)
    }

    @Test
    fun `adding the missing account restores the requested pair once when the picker resumes`() = runBlocking {
        openPicker()
        viewModel.select(id)
        verify(launcher).initiateLaunch(chain, wallet, returnToCaller = true)
        assertNull(viewModel.accountWarning.value)

        val updated = walletWithAccount(present = true)
        updateWallet(updated)
        viewModel.accountAdded(previous)
        verifyNoInteractions(communicator, router)
        assertEquals(listOf(id), resumePicker())
        assertEquals(emptyList<FullChainAssetId>(), resumePicker())
        viewModel.accountAdded(id)

        verify(interactor).shouldClearOpposite(eqAsset(id), eq(opposite), eq(selectingPay), eq(42L), any())
        verifySelection(clearOpposite = false)
    }

    @Test
    fun `a newly visible address is not selectable until cloud creation finishes`() = runBlocking {
        openPicker()
        viewModel.select(id)
        creatingAccount.value = true
        updateWallet(walletWithAccount(present = true))
        viewModel.select(id)
        assertEquals(emptyList<FullChainAssetId>(), resumePicker())
        verifyNoInteractions(communicator, router)
        verify(launcher).initiateLaunch(chain, wallet, returnToCaller = true)

        creatingAccount.value = false
        assertEquals(listOf(id), resumePicker())
        verifySelection(clearOpposite = false)
    }

    @Test
    fun `failed cloud account creation reports the error and releases the pending selection`() = runBlocking {
        openPicker()
        viewModel.select(id)

        accountError("Could not create account")
        assertEquals("Could not create account", viewModel.errorLiveData.value?.peekContent())
        updateWallet(walletWithAccount(present = true))
        assertEquals(emptyList<FullChainAssetId>(), resumePicker())
        verifyNoInteractions(communicator, router)
    }

    @Test
    fun `cancelling the account flow keeps the picker open for a deliberate retry`() = runBlocking {
        openPicker()
        viewModel.select(id)
        assertEquals(emptyList<FullChainAssetId>(), resumePicker())
        verify(launcher).initiateLaunch(chain, wallet, returnToCaller = true)
        verifyNoInteractions(communicator, router)

        viewModel.select(id)
        verify(launcher, times(2)).initiateLaunch(chain, wallet, returnToCaller = true)
        verifyNoInteractions(communicator, router)
    }

    @Test
    fun `an account for another network does not complete the pending selection`() = runBlocking {
        openPicker()
        viewModel.select(id)
        val updated = walletWithAccount(present = false)
        whenever(updated.hasAccountIn(otherChain)).thenReturn(true)
        updateWallet(updated)

        assertEquals(emptyList<FullChainAssetId>(), resumePicker())
        viewModel.accountAdded(opposite)
        verify(interactor, never()).asset(available, opposite)
        verifyNoInteractions(communicator, router)
    }

    @Test
    fun `switching wallets while adding an account closes the picker without returning a token`() = runBlocking {
        openPicker()
        viewModel.select(id)
        val other = walletWithAccount(present = true, walletId = 43L)
        updateWallet(other)

        assertEquals(emptyList<FullChainAssetId>(), resumePicker())
        assertSame(other, withTimeout(5_000) { viewModel.walletChanged.first() })
        viewModel.close()
        verify(router).back()
        verifyNoInteractions(communicator)
    }

    @Test
    fun `an available token with an incompatible opposite returns clearOpposite without launching account creation`() = runBlocking {
        whenever(wallet.hasAccountIn(chain)).thenReturn(true)
        openPicker(clearOpposite = true)
        viewModel.select(id)

        verify(interactor).shouldClearOpposite(eqAsset(id), eq(opposite), eq(selectingPay), eq(42L), any())
        verifySelection(clearOpposite = true)
        assertNull(viewModel.accountWarning.value)
        verifyNoInteractions(launcher, router)
    }

    @Test
    fun `a wallet change during compatibility lookup discards the result`() = runBlocking {
        whenever(wallet.hasAccountIn(chain)).thenReturn(true)
        val other = walletWithAccount(present = true, walletId = 43L)
        openPicker()
        whenever(accountRepository.getSelectedMetaAccount()).thenReturn(wallet, other)

        viewModel.select(id)

        verify(interactor).shouldClearOpposite(eqAsset(id), eq(opposite), eq(selectingPay), eq(42L), any())
        verifyNoInteractions(communicator, launcher)
    }

    @Test
    fun `watch-only wallet shows the account warning`() = runBlocking { assertWarning(Type.WATCH_ONLY) }

    @Test
    fun `Ledger wallet shows the account warning`() = runBlocking { assertWarning(Type.LEDGER) }

    @Test
    fun `Polkadot Vault wallet shows the account warning`() = runBlocking { assertWarning(Type.POLKADOT_VAULT) }

    private fun verifyFilterEvent(source: String, mode: String) {
        verify(analyticsService).track(
            argThat {
                it is AnalyticsEvent.SwapNetworkFilterChanged &&
                    it.name == "swap_network_filter_changed" &&
                    it.properties == mapOf("source" to source, "mode" to mode)
            }
        )
    }

    private fun verifyPickerFailure(reason: String) {
        verify(analyticsService).track(
            argThat {
                it is AnalyticsEvent.SwapTokenPickerLoadFailed &&
                    it.name == "swap_token_picker_load_failed" &&
                    it.properties == mapOf("side" to if (selectingPay) "pay" else "receive", "reason" to reason)
            }
        )
    }

    private fun SwapTokenSelectionData.copyForNetworkTest() = SwapTokenSelectionData(
        assets = assets,
        chains = listOf(chain),
        compatible = compatible,
        hasOpposite = hasOpposite
    )

    private fun networkChanges(
        added: Set<ChainId> = emptySet(),
        removed: Set<ChainId> = emptySet()
    ) = SwapNetworkSelectionState.Changes(added = added, removed = removed)

    private suspend fun selectNetwork(chainId: ChainId): SwapTokenSelectionModel {
        val screen = viewModel.screen.first { !it.loading }
        val chip = screen.chips.filterIsInstance<SwapNetworkChip.Network>().first { it.network.chainId == chainId }
        viewModel.chipClicked(chip)
        return assertNetworkFilter(setOf(chainId))
    }

    private suspend fun assertNetworkFilter(networks: Set<ChainId>): SwapTokenSelectionModel {
        val screen = withTimeout(5_000) {
            viewModel.screen.first { model ->
                val active = model.chips.filterIsInstance<SwapNetworkChip.Network>()
                    .filter { it.network.selected }
                    .map { it.network.chainId }
                    .toSet()
                !model.loading && active == networks
            }
        }
        assertEquals(networks, screen.networks.filter { it.selected }.map { it.chainId }.toSet())
        assertEquals(networks.isEmpty(), screen.chips.filterIsInstance<SwapNetworkChip.All>().single().selected)
        verify(interactor, atLeastOnce()).groups(available, "", networks)
        return screen
    }

    private suspend fun assertWarning(type: Type) {
        val warning = mock(SwapAccountWarning::class.java)
        whenever(wallet.type).thenReturn(type)
        whenever(formatter.accountWarning(type, "Ethereum", "USDC", selectingPay)).thenReturn(warning)
        openPicker()
        viewModel.select(id)

        assertSame(warning, viewModel.accountWarning.value?.peekContent())
        verifyNoInteractions(communicator, router, launcher)
    }

    private fun selectionData(regionRestricted: Set<FullChainAssetId>) = SwapTokenSelectionData(
        assets = emptyList(),
        chains = listOf(chain, otherChain),
        compatible = setOf(id),
        hasOpposite = true,
        regionRestricted = regionRestricted,
    )

    private fun walletWithAccount(present: Boolean, walletId: Long = request.metaAccountId): MetaAccount {
        val account = mock(MetaAccount::class.java)
        whenever(account.id).thenReturn(walletId)
        whenever(account.type).thenReturn(Type.SECRETS)
        whenever(account.hasAccountIn(chain)).thenReturn(present)
        return account
    }

    private suspend fun openPicker(clearOpposite: Boolean = false) {
        whenever(accountRepository.getSelectedMetaAccount()).thenAnswer { selectedWallet.value }
        whenever(interactor.shouldClearOpposite(eqAsset(id), eq(opposite), eq(selectingPay), eq(42L), any())).thenReturn(clearOpposite)
        createViewModel()
        clearInvocations(launcher)
        val screen = withTimeout(5_000) { viewModel.screen.first { availableRow in it.items } }
        assertEquals(if (selectingPay) "Pay" else "Receive", screen.title)
        verify(formatter).tokens(emptyMap(), available, previous, wallet)
    }

    private fun createViewModel() {
        viewModel = AssetSwapFlowViewModel(
            interactor = interactor,
            formatter = formatter,
            networkSelectionRepository = networkSelectionRepository,
            router = router,
            resourceManager = resources,
            accountRepository = accountRepository,
            addAccountLauncherFactory = launcherFactory,
            communicator = communicator,
            analyticsService = analyticsService,
            request = request,
        )
    }

    private suspend fun updateWallet(updated: MetaAccount) {
        selectedWallet.value = updated
        withTimeout(5_000) { viewModel.screen.first { updatedRow in it.items } }
    }

    private suspend fun resumePicker(): List<FullChainAssetId> = coroutineScope {
        val additions = mutableListOf<FullChainAssetId>()
        val observer = launch(dispatcher) {
            viewModel.addedAccountAsset.collect { added ->
                additions += added
                viewModel.accountAdded(added)
            }
        }
        dispatcher.scheduler.runCurrent()
        observer.cancelAndJoin()
        additions
    }

    private fun verifySelection(clearOpposite: Boolean) {
        verify(communicator).respond(
            argThat {
                it.requestId == request.requestId && it.metaAccountId == request.metaAccountId && it.selectingPay == selectingPay &&
                    it.asset.fullChainAssetId == id && it.clearOpposite == clearOpposite
            }
        )
        verifyNoMoreInteractions(communicator)
    }
}
