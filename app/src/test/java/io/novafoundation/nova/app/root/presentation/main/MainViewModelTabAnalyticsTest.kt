package io.novafoundation.nova.app.root.presentation.main

import io.novafoundation.nova.analytics.FeatureId
import io.novafoundation.nova.analytics.RealFeatureOpenedTracker
import io.novafoundation.nova.app.R
import io.novafoundation.nova.app.root.presentation.RootRouter
import io.novafoundation.nova.common.data.legal.LegalConsentRepository
import io.novafoundation.nova.common.utils.sequrity.AutomaticInteractionGate
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_ahm_api.domain.ChainMigrationDetailsSelectToShowUseCase
import io.novafoundation.nova.feature_push_notifications.domain.interactor.WelcomePushNotificationsInteractor
import io.novafoundation.nova.feature_versions_api.domain.UpdateNotificationsInteractor
import io.novafoundation.nova.test_shared.RecordingAnalyticsService
import io.novafoundation.nova.test_shared.SentEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock

class MainViewModelTabAnalyticsTest {

    private val updateNotificationsInteractor = mock(UpdateNotificationsInteractor::class.java)

    private val automaticInteractionGate = mock(AutomaticInteractionGate::class.java)

    private val welcomePushNotificationsInteractor = mock(WelcomePushNotificationsInteractor::class.java)

    private val legalConsentRepository = mock(LegalConsentRepository::class.java)

    private val accountRepository = mock(AccountRepository::class.java)

    private val rootRouter = mock(RootRouter::class.java)

    private val chainMigrationDetailsSelectToShowUseCase = mock(ChainMigrationDetailsSelectToShowUseCase::class.java)

    private val analyticsService = RecordingAnalyticsService()

    private val featureOpenedTracker = RealFeatureOpenedTracker(analyticsService)

    private lateinit var viewModel: MainViewModel

    @Before
    fun setup() {
        // Start-up checks run in coroutines; a dispatcher that is never advanced keeps them out of these tests.
        Dispatchers.setMain(StandardTestDispatcher())

        viewModel = MainViewModel(
            updateNotificationsInteractor = updateNotificationsInteractor,
            automaticInteractionGate = automaticInteractionGate,
            welcomePushNotificationsInteractor = welcomePushNotificationsInteractor,
            legalConsentRepository = legalConsentRepository,
            accountRepository = accountRepository,
            rootRouter = rootRouter,
            chainMigrationDetailsSelectToShowUseCase = chainMigrationDetailsSelectToShowUseCase,
            analyticsService = analyticsService,
            featureOpenedTracker = featureOpenedTracker
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `returning to swaps from another section tab reports swap again`() {
        openSwapsTab()

        viewModel.onDestinationChanged(R.id.voteFragment)
        openSwapsTab()

        assertEquals(listOf("swap", "swap"), reportedFeatures())
    }

    @Test
    fun `returning to swaps through assets keeps swap as the current feature`() {
        openSwapsTab()

        viewModel.onDestinationChanged(R.id.walletFragment)
        openSwapsTab()

        assertEquals(listOf("swap"), reportedFeatures())
    }

    @Test
    fun `a section tab opened after assets still lets swap count again`() {
        openSwapsTab()

        viewModel.onDestinationChanged(R.id.walletFragment)
        viewModel.onDestinationChanged(R.id.profileFragment)
        openSwapsTab()

        assertEquals(listOf("swap", "swap"), reportedFeatures())
    }

    @Test
    fun `switching tabs does not clear a feature other than swap`() {
        featureOpenedTracker.onFeatureOpened(FeatureId.STAKING)

        viewModel.onDestinationChanged(R.id.dAppsFragment)
        featureOpenedTracker.onFeatureOpened(FeatureId.STAKING)

        assertEquals(listOf("staking"), reportedFeatures())
    }

    @Test
    fun `tab switches are still reported`() {
        viewModel.onDestinationChanged(R.id.walletFragment)

        viewModel.onDestinationChanged(R.id.swapsTabFragment)
        viewModel.onDestinationChanged(R.id.stakingDashboardFragment)

        assertEquals(
            listOf(SentEvent("tab_switched", mapOf("tab" to "swaps")), SentEvent("tab_switched", mapOf("tab" to "staking"))),
            analyticsService.sentEvents
        )
    }

    /** The bottom bar selects the tab, then the shown swap form reports its entry. */
    private fun openSwapsTab() {
        viewModel.onDestinationChanged(R.id.swapsTabFragment)
        featureOpenedTracker.onFeatureOpened(FeatureId.SWAP)
    }

    private fun reportedFeatures(): List<Any?> {
        return analyticsService.sentEvents
            .filter { it.name == "feature_opened" }
            .map { it.properties["feature_id"] }
    }
}
