package io.novafoundation.nova.app.root.presentation.main

import io.novafoundation.nova.app.R
import io.novafoundation.nova.app.root.presentation.RootRouter
import io.novafoundation.nova.common.base.BaseViewModel
import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.analytics.FeatureId
import io.novafoundation.nova.analytics.FeatureOpenedTracker
import io.novafoundation.nova.common.data.legal.LegalConsentRepository
import io.novafoundation.nova.common.utils.sequrity.AutomaticInteractionGate
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_ahm_api.domain.ChainMigrationDetailsSelectToShowUseCase
import io.novafoundation.nova.feature_push_notifications.domain.interactor.WelcomePushNotificationsInteractor
import io.novafoundation.nova.feature_versions_api.domain.UpdateNotificationsInteractor
import kotlinx.coroutines.launch

class MainViewModel(
    updateNotificationsInteractor: UpdateNotificationsInteractor,
    private val automaticInteractionGate: AutomaticInteractionGate,
    private val welcomePushNotificationsInteractor: WelcomePushNotificationsInteractor,
    private val legalConsentRepository: LegalConsentRepository,
    private val accountRepository: AccountRepository,
    private val rootRouter: RootRouter,
    private val chainMigrationDetailsSelectToShowUseCase: ChainMigrationDetailsSelectToShowUseCase,
    private val analyticsService: AnalyticsService,
    private val featureOpenedTracker: FeatureOpenedTracker
) : BaseViewModel() {

    init {
        updateNotificationsInteractor.allowInAppUpdateCheck()
        automaticInteractionGate.initialPinPassed()

        checkLegalConsent()

        if (welcomePushNotificationsInteractor.needToShowWelcomeScreen()) {
            rootRouter.openPushWelcome()
        }

        launch {
            val chainIdsToShowMigrationDetails = chainMigrationDetailsSelectToShowUseCase.getChainIdsToShowMigrationDetails()
            chainIdsToShowMigrationDetails.forEach {
                rootRouter.openChainMigrationDetails(it)
            }
        }
    }

    /**
     * Only users that already have a wallet are asked to accept the updated documents - someone who has just
     * onboarded has accepted them on the welcome screen already.
     */
    private var currentTab: String? = null

    fun onDestinationChanged(destinationId: Int) {
        val tab = tabNameFor(destinationId) ?: return
        if (tab == currentTab) return

        val previousTab = currentTab
        currentTab = tab

        if (previousTab != null) {
            analyticsService.track(AnalyticsEvent.TabSwitched(tab))
        }

        // The Swaps tab reports its own feature_opened; the other section tabs do not report theirs yet, so opening
        // one of them must let the next swap entry count again (iOS reports those tabs as features). Assets belongs
        // to no section, so a round trip through it leaves swap as the current feature, as on iOS.
        val openedAnotherSectionTab = tab != SWAPS_TAB && tab != ASSETS_TAB
        if (openedAnotherSectionTab) {
            featureOpenedTracker.onFeatureLeft(FeatureId.SWAP)
        }
    }

    private fun tabNameFor(destinationId: Int): String? = when (destinationId) {
        R.id.walletFragment -> ASSETS_TAB
        R.id.swapsTabFragment -> SWAPS_TAB
        R.id.voteFragment -> "vote"
        R.id.dAppsFragment -> "dapps"
        R.id.stakingDashboardFragment -> "staking"
        R.id.profileFragment -> "settings"
        else -> null
    }

    private fun checkLegalConsent() = launch {
        if (!accountRepository.hasActiveMetaAccounts()) return@launch

        if (legalConsentRepository.isConsentRequired()) {
            rootRouter.openLegalConsent()
        }
    }

    private companion object {
        const val ASSETS_TAB = "assets"
        const val SWAPS_TAB = "swaps"
    }
}
