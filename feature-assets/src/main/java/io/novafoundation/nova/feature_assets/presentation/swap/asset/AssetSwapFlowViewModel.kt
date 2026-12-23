package io.novafoundation.nova.feature_assets.presentation.swap.asset

import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.feature_account_api.presenatation.mixin.addAccountChooser.AddAccountLauncherPresentationFactory
import io.novafoundation.nova.feature_account_api.domain.model.LightMetaAccount
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.take
import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.analytics.SwapNetworkFilterSource
import io.novafoundation.nova.analytics.SwapNetworkFilterMode
import io.novafoundation.nova.analytics.SwapTokenPickerSide
import io.novafoundation.nova.analytics.SwapLoadFailureReason
import androidx.lifecycle.MutableLiveData
import io.novafoundation.nova.common.utils.Event
import io.novafoundation.nova.common.utils.event
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapFlowSession
import kotlinx.coroutines.plus
import io.novafoundation.nova.feature_swap_api.domain.model.SwapRestrictionKind
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import androidx.lifecycle.viewModelScope
import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.domain.onError
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.firstIfLoaded
import io.novafoundation.nova.common.utils.withSafeLoading
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_assets.R
import io.novafoundation.nova.feature_assets.domain.swap.SwapNetworkSelectionRepository
import io.novafoundation.nova.feature_assets.domain.swap.SwapTokenSelectionData
import io.novafoundation.nova.feature_assets.domain.swap.SwapTokenSelectionInteractor
import io.novafoundation.nova.feature_assets.presentation.AssetsRouter
import io.novafoundation.nova.feature_swap_api.presentation.navigation.SwapTokenSelectionCommunicator
import io.novafoundation.nova.feature_wallet_api.presentation.model.fullChainAssetId
import io.novafoundation.nova.feature_wallet_api.presentation.model.toAssetPayload
import io.novafoundation.nova.runtime.ext.defaultComparator
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch

class AssetSwapFlowViewModel(
    private val interactor: SwapTokenSelectionInteractor,
    private val formatter: SwapTokenSelectionFormatter,
    private val networkSelectionRepository: SwapNetworkSelectionRepository,
    private val router: AssetsRouter,
    private val resourceManager: ResourceManager,
    private val accountRepository: AccountRepository,
    addAccountLauncherFactory: AddAccountLauncherPresentationFactory,
    private val communicator: SwapTokenSelectionCommunicator,
    private val analyticsService: AnalyticsService,
    private val request: SwapTokenSelectionCommunicator.Request
) : BaseViewModel() {

    private val pendingAsset = MutableStateFlow<FullChainAssetId?>(null)

    val addAccountLauncher = addAccountLauncherFactory.create(viewModelScope) { message ->
        pendingAsset.value = null
        showError(message)
    }

    internal val accountWarning = MutableLiveData<Event<SwapAccountWarning>>()

    private val selectedWallet = accountRepository.selectedMetaAccountFlow().shareInBackground()

    internal val walletChanged = selectedWallet.filter { it.id != request.metaAccountId }.take(1)

    val query = MutableStateFlow("")

    private val selectedNetworks = MutableStateFlow<Set<ChainId>>(emptySet())

    private val retries = MutableStateFlow(0)

    private val selecting = MutableStateFlow(false)

    private val creatingAccount = addAccountLauncher.creatingAccount

    private val busy = combine(
        selecting,
        creatingAccount
    ) { selecting, creating -> selecting || creating }

    private var selectionJob: Job? = null

    private val directionsScope = viewModelScope + SwapFlowSession(request.swapSessionId)

    private val data = retries.flatMapLatest {
        interactor.observe(request.metaAccountId, request.oppositeAsset?.fullChainAssetId, request.selectingPay, directionsScope)
            .withSafeLoading()
            .onError { error ->
                if (error is CancellationException) throw error
                error.printStackTrace()
                if (selectedWallet.first().id == request.metaAccountId) {
                    analyticsService.track(
                        AnalyticsEvent.SwapTokenPickerLoadFailed(
                            side = if (request.selectingPay) SwapTokenPickerSide.PAY else SwapTokenPickerSide.RECEIVE,
                            reason = SwapLoadFailureReason.from(error)
                        )
                    )
                }
            }
    }.shareInBackground()

    // The account flow can finish in the cloud backup sheet or on another navigation host.
    // Consume this only when the picker is visible again.
    internal val addedAccountAsset = combine(
        pendingAsset,
        selectedWallet,
        data,
        creatingAccount
    ) { id, wallet, state, creating ->
        if (creating || id == null || wallet.id != request.metaAccountId || state !is ExtendedLoadingState.Loaded) return@combine null
        val chain = state.data.chains.firstOrNull { it.id == id.chainId } ?: return@combine null
        id.takeIf { wallet.hasAccountIn(chain) }
    }.filterNotNull()

    private val networkSelectionFlow = combine(
        networkSelectionRepository.savedNetworks(),
        selectedNetworks
    ) { savedNetworkIds, selectedNetworkIds ->
        NetworkSelection(savedNetworkIds, selectedNetworkIds)
    }

    internal val screen = combine(
        data,
        query,
        networkSelectionFlow,
        busy,
        selectedWallet
    ) { state, query, networkSelection, selecting, wallet ->
        val title = resourceManager.getString(if (request.selectingPay) R.string.swap_select_pay_title else R.string.swap_select_receive_title)
        when (state) {
            ExtendedLoadingState.Loading -> SwapTokenSelectionModel(title, loading = true)
            is ExtendedLoadingState.Error -> SwapTokenSelectionModel(title, failed = true)
            is ExtendedLoadingState.Loaded -> loadedScreen(title, state.data, query, networkSelection, selecting, wallet)
        }
    }.shareInBackground()

    fun retry() {
        retries.value += 1
    }

    fun close() {
        selectionJob?.cancel()
        router.back()
    }

    internal fun chipClicked(chip: SwapNetworkChip) {
        val previousNetworks = selectedNetworks.value
        when (chip) {
            is SwapNetworkChip.All -> selectedNetworks.value = emptySet()
            is SwapNetworkChip.Network -> {
                val id = chip.network.chainId
                selectedNetworks.value = if (id in selectedNetworks.value) selectedNetworks.value - id else selectedNetworks.value + id
            }
            is SwapNetworkChip.More -> Unit // The Fragment presents the network selection sheet.
        }
        trackNetworkFilterChange(previousNetworks, SwapNetworkFilterSource.CHIP)
    }

    internal fun saveNetworks(changes: SwapNetworkSelectionState.Changes) {
        if (changes.added.isEmpty() && changes.removed.isEmpty()) return

        val previousNetworks = selectedNetworks.value
        networkSelectionRepository.updateNetworks(added = changes.added, removed = changes.removed)
        selectedNetworks.value = (previousNetworks + changes.added) - changes.removed
        trackNetworkFilterChange(previousNetworks, SwapNetworkFilterSource.NETWORKS_SHEET)
    }

    private fun trackNetworkFilterChange(previousNetworks: Set<ChainId>, source: SwapNetworkFilterSource) {
        val networks = selectedNetworks.value
        if (networks == previousNetworks) return

        analyticsService.track(
            AnalyticsEvent.SwapNetworkFilterChanged(
                source = source,
                mode = if (networks.isEmpty()) SwapNetworkFilterMode.ALL else SwapNetworkFilterMode.FILTERED
            )
        )
    }

    private fun loadedScreen(
        title: String,
        data: SwapTokenSelectionData,
        query: String,
        networkSelection: NetworkSelection,
        selecting: Boolean,
        wallet: MetaAccount
    ): SwapTokenSelectionModel {
        val chips = interactor.networkChips(data.chains, networkSelection.savedNetworkIds)
        val availableNetworks = data.chains.map { it.id }.toSet()
        val selected = networkSelection.selectedNetworkIds.intersect(availableNetworks)
        val moreCount = data.chains.size - chips.size
        val networks = (interactor.networkChips(data.chains, emptySet()) + data.chains.sortedWith(Chain.defaultComparator())).distinctBy { it.id }
        return SwapTokenSelectionModel(
            title = title,
            items = formatter.tokens(
                interactor.groups(data, query, selected),
                data,
                request.selectedAsset?.fullChainAssetId,
                wallet
            ),
            networks = networks.map { formatter.network(it, it.id in selected) },
            chips = buildList {
                add(SwapNetworkChip.All(resourceManager.getString(R.string.common_all), selected.isEmpty()))
                addAll(chips.map { SwapNetworkChip.Network(formatter.network(it, it.id in selected)) })
                add(
                    SwapNetworkChip.More(
                        if (moreCount > 0) {
                            resourceManager.getString(R.string.swap_select_more_networks, moreCount)
                        } else {
                            resourceManager.getString(R.string.select_network_title)
                        }
                    )
                )
            },
            selecting = selecting
        )
    }

    private fun showRegionUnavailable() {
        showError(resourceManager.getString(R.string.swap_select_unavailable), resourceManager.getString(R.string.swap_region_unavailable))
    }

    fun select(id: FullChainAssetId) {
        if (selecting.value || creatingAccount.value) return

        pendingAsset.value = null
        selectToken(id, allowAdding = true)
    }

    fun accountAdded(id: FullChainAssetId) {
        if (!pendingAsset.compareAndSet(id, null)) return

        selectToken(id, allowAdding = false)
    }

    private fun selectToken(id: FullChainAssetId, allowAdding: Boolean) {
        selecting.value = true
        selectionJob = launch {
            runCatchingCancellable {
                val loaded = data.firstIfLoaded() ?: return@runCatchingCancellable
                if (loaded.restrictionKind(id) == SwapRestrictionKind.REGION) return@runCatchingCancellable showRegionUnavailable()

                val asset = interactor.asset(loaded, id) ?: return@runCatchingCancellable
                val chain = loaded.chains.firstOrNull { it.id == id.chainId } ?: return@runCatchingCancellable
                val wallet = accountRepository.getSelectedMetaAccount()
                if (wallet.id != request.metaAccountId) return@runCatchingCancellable
                if (!wallet.hasAccountIn(chain)) {
                    if (allowAdding) addAccount(wallet, chain, asset)
                    return@runCatchingCancellable
                }

                val clearOpposite = interactor.shouldClearOpposite(
                    id,
                    request.oppositeAsset?.fullChainAssetId,
                    request.selectingPay,
                    request.metaAccountId,
                    directionsScope
                )
                val current = accountRepository.getSelectedMetaAccount()
                if (current.id != request.metaAccountId || !current.hasAccountIn(chain)) return@runCatchingCancellable

                communicator.respond(
                    SwapTokenSelectionCommunicator.Response(
                        requestId = request.requestId,
                        selectingPay = request.selectingPay,
                        asset = asset.toAssetPayload(),
                        metaAccountId = request.metaAccountId,
                        clearOpposite = clearOpposite
                    )
                )
            }.onFailure { error ->
                if (error is SwapRegionUnavailableException) {
                    showRegionUnavailable()
                } else {
                    showError(resourceManager.getString(R.string.swap_select_route_error))
                }
            }
        }.also { job -> job.invokeOnCompletion { selecting.value = false } }
    }

    private fun addAccount(wallet: MetaAccount, chain: Chain, asset: Chain.Asset) {
        val canAdd = wallet.type == LightMetaAccount.Type.SECRETS

        if (canAdd) {
            pendingAsset.value = asset.fullId
            addAccountLauncher.initiateLaunch(chain, wallet, returnToCaller = true)
        } else {
            accountWarning.value = formatter.accountWarning(wallet.type, chain.name, asset.symbol.value, request.selectingPay).event()
        }
    }

    private class NetworkSelection(val savedNetworkIds: Set<ChainId>, val selectedNetworkIds: Set<ChainId>)
}
