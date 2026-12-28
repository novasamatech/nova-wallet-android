package io.novafoundation.nova.app.root.navigation.navigators.swap

import android.os.Bundle
import androidx.navigation.NavAction
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import io.novafoundation.nova.analytics.AnalyticsPromptState
import io.novafoundation.nova.app.R
import io.novafoundation.nova.app.root.navigation.holders.RootNavigationHolder
import io.novafoundation.nova.app.root.navigation.holders.SplitScreenNavigationHolder
import io.novafoundation.nova.app.root.navigation.navigators.NavigationHoldersRegistry
import io.novafoundation.nova.app.root.navigation.navigators.Navigator
import io.novafoundation.nova.common.resources.ContextManager
import io.novafoundation.nova.feature_account_api.presenatation.account.add.AddAccountPayload
import io.novafoundation.nova.feature_account_api.presenatation.account.add.ImportAccountPayload
import io.novafoundation.nova.feature_account_api.presenatation.account.add.ImportType
import io.novafoundation.nova.feature_wallet_connect_impl.WalletConnectRouter
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

class SwapAccountNavigationTest {

    private val root = mock(NavController::class.java)

    private val split = mock(NavController::class.java)

    private val chainAccount = AddAccountPayload.ChainAccount(chainId = "ethereum", metaId = 42L, returnToCaller = true)

    private lateinit var navigator: Navigator

    @Before
    fun setUp() {
        val context = mock(ContextManager::class.java)
        val registry = NavigationHoldersRegistry(
            splitScreenNavigationHolder = SplitScreenNavigationHolder(context).apply { attach(split) },
            rootNavigationHolder = RootNavigationHolder(context).apply { attach(root) }
        )
        val destination = mock(NavDestination::class.java)
        `when`(root.currentDestination).thenReturn(destination)
        `when`(destination.getAction(R.id.action_import_nav_graph)).thenReturn(NavAction(0))
        `when`(destination.getAction(R.id.action_open_mnemonic_nav_graph)).thenReturn(NavAction(0))
        navigator = Navigator(
            navigationHoldersRegistry = registry,
            walletConnectDelegate = mock(WalletConnectRouter::class.java),
            analyticsPromptState = mock(AnalyticsPromptState::class.java),
            swapTabNavigator = SwapTabNavigator(registry)
        )
    }

    @Test
    fun `create keeps the swap dialog in its own navigation stack`() {
        mockConstruction(Bundle::class.java).use { bundles ->
            navigator.openMnemonicScreen(accountName = null, addAccountPayload = chainAccount)
            verify(root).navigate(R.id.action_open_mnemonic_nav_graph, bundles.constructed().single(), null, null)
        }
        navigator.finishChainAccountAddition()
        verify(root).popBackStack(R.id.splitScreenFragment, false)
        verifyNoInteractions(split)
    }

    @Test
    fun `import returns to the existing split screen without navigating the picker`() {
        mockConstruction(Bundle::class.java).use { bundles ->
            navigator.openImportAccountScreen(ImportAccountPayload(importType = ImportType.Seed, addAccountPayload = chainAccount))
            verify(root).navigate(R.id.action_import_nav_graph, bundles.constructed().single(), null, null)
        }
        navigator.finishChainAccountAddition()
        verify(root).popBackStack(R.id.splitScreenFragment, false)
        verifyNoInteractions(split)
    }
}
