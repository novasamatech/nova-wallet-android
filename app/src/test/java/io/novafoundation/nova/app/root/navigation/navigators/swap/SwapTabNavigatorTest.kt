package io.novafoundation.nova.app.root.navigation.navigators.swap

import android.os.Bundle
import androidx.navigation.NavAction
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavGraph
import androidx.navigation.NavOptions
import io.novafoundation.nova.app.R
import io.novafoundation.nova.app.root.navigation.holders.RootNavigationHolder
import io.novafoundation.nova.app.root.navigation.holders.SplitScreenNavigationHolder
import io.novafoundation.nova.app.root.navigation.navigators.NavigationHoldersRegistry
import io.novafoundation.nova.common.resources.ContextManager
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapEntryPoint
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapDirectionParcel
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_wallet_api.presentation.model.AssetPayload
import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentMatchers.isNull
import org.mockito.ArgumentMatchers.same
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

class SwapTabNavigatorTest {

    private val contextManager = mock(ContextManager::class.java)

    private val splitHolder = SplitScreenNavigationHolder(contextManager)

    private val rootHolder = RootNavigationHolder(contextManager)

    private val registry = NavigationHoldersRegistry(splitHolder, rootHolder)

    private val screenController = mock(NavController::class.java)

    private val tabController = mock(NavController::class.java)

    private val screenDestination = mock(NavDestination::class.java)

    private val tabDestination = mock(NavDestination::class.java)

    private val tabGraph = mock(NavGraph::class.java)

    private val navigator = SwapTabNavigator(registry)

    @Before
    fun setUp() {
        splitHolder.attach(screenController)
        `when`(screenController.currentDestination).thenReturn(screenDestination)
        `when`(screenDestination.getAction(R.id.back_to_main)).thenReturn(NavAction(0))
        `when`(tabController.currentDestination).thenReturn(tabDestination)
        `when`(tabDestination.id).thenReturn(R.id.walletFragment)
        `when`(tabController.graph).thenReturn(tabGraph)
        `when`(tabGraph.startDestination).thenReturn(R.id.walletFragment)
    }

    @Test
    fun `asset detail opens main swaps tab with its token and clears screens above main`() {
        val settings = SwapSettingsPayload.DefaultFlow(AssetPayload("chain", 0), SwapEntryPoint.ASSET_DETAILS)
        mockConstruction(Bundle::class.java).use { bundles ->
            navigator.attach(tabController)
            navigator.openSwaps(settings)

            verify(screenController).navigate(R.id.back_to_main, null, null, null)
            val saved = ArgumentCaptor.forClass(SwapSettingsPayload::class.java)
            val bundle = bundles.constructed().single()
            verify(bundle).putParcelable(anyString(), saved.capture())
            assertSame(settings, saved.value)

            val options = ArgumentCaptor.forClass(NavOptions::class.java)
            verify(tabController).navigate(eq(R.id.swapsTabFragment), same(bundle), options.capture())
            assertEquals(R.id.walletFragment, options.value.popUpTo)
            assertTrue(options.value.shouldLaunchSingleTop())
        }
    }

    @Test
    fun `request survives main view recreation and is delivered once`() {
        val settings = SwapSettingsPayload.RepeatOperation(
            assetIn = AssetPayload("chain", 0),
            assetOut = AssetPayload("chain", 2),
            amount = BigInteger.valueOf(123),
            direction = SwapDirectionParcel.SPECIFIED_OUT,
            source = SwapEntryPoint.OPERATION_DETAILS
        )
        mockConstruction(Bundle::class.java).use { bundles ->
            navigator.openSwaps(settings)
            verifyNoInteractions(tabController)
            navigator.attach(tabController)
            navigator.detach(tabController)
            navigator.attach(tabController)

            val saved = ArgumentCaptor.forClass(SwapSettingsPayload::class.java)
            verify(bundles.constructed().single()).putParcelable(anyString(), saved.capture())
            assertSame(settings, saved.value)
        }
    }

    @Test
    fun `opening already selected swaps without payload preserves the draft`() {
        `when`(tabDestination.id).thenReturn(R.id.swapsTabFragment)
        mockConstruction(Bundle::class.java).use { bundles ->
            navigator.attach(tabController)
            navigator.openSwaps()

            assertTrue(bundles.constructed().isEmpty())
        }
    }

    @Test
    fun `each explicit token action is delivered even while swaps is already selected`() {
        `when`(tabDestination.id).thenReturn(R.id.swapsTabFragment)
        val settings = SwapSettingsPayload.DefaultFlow(AssetPayload("chain", 0), SwapEntryPoint.ASSET_DETAILS)
        mockConstruction(Bundle::class.java).use { bundles ->
            navigator.attach(tabController)
            navigator.openSwaps(settings)
            navigator.openSwaps(settings)

            assertEquals(2, bundles.constructed().size)
            bundles.constructed().forEach { bundle ->
                verify(bundle).putParcelable(anyString(), same(settings))
                val options = ArgumentCaptor.forClass(NavOptions::class.java)
                verify(tabController).navigate(eq(R.id.swapsTabFragment), same(bundle), options.capture())
            }
        }
    }

    @Test
    fun `swaps tab is reported selected while it is the current tab`() {
        `when`(tabDestination.id).thenReturn(R.id.swapsTabFragment)
        navigator.attach(tabController)

        assertTrue(navigator.isSwapsTabSelected())
    }

    @Test
    fun `swaps tab is not reported selected after switching to another tab`() {
        navigator.attach(tabController)

        assertFalse(navigator.isSwapsTabSelected())
    }

    @Test
    fun `swaps tab is not reported selected when tabs were never attached`() {
        `when`(tabDestination.id).thenReturn(R.id.swapsTabFragment)

        assertFalse(navigator.isSwapsTabSelected())
    }

    @Test
    fun `swaps tab stays selected while a screen covers the main screen`() {
        `when`(tabDestination.id).thenReturn(R.id.swapsTabFragment)
        navigator.attach(tabController)

        navigator.detach(tabController)

        assertTrue(navigator.isSwapsTabSelected())
    }

    @Test
    fun `another tab selected before the tabs were detached is remembered`() {
        `when`(tabDestination.id).thenReturn(R.id.swapsTabFragment)
        navigator.attach(tabController)
        `when`(tabDestination.id).thenReturn(R.id.voteFragment)

        navigator.detach(tabController)

        assertFalse(navigator.isSwapsTabSelected())
    }

    @Test
    fun `detaching an old tab controller keeps the attached one`() {
        `when`(tabDestination.id).thenReturn(R.id.swapsTabFragment)
        navigator.attach(tabController)

        navigator.detach(mock(NavController::class.java))

        assertTrue(navigator.isSwapsTabSelected())
    }

    @Test
    fun `a reattached controller answers from its own state`() {
        `when`(tabDestination.id).thenReturn(R.id.swapsTabFragment)
        navigator.attach(tabController)
        navigator.detach(tabController)
        `when`(tabDestination.id).thenReturn(R.id.walletFragment)

        navigator.attach(tabController)

        assertFalse(navigator.isSwapsTabSelected())
    }

    @Test
    fun `opening swaps without a token is queued until the tabs are attached`() {
        mockConstruction(Bundle::class.java).use { bundles ->
            navigator.openSwaps()
            verifyNoInteractions(tabController)
            navigator.attach(tabController)
            navigator.detach(tabController)
            navigator.attach(tabController)

            val bundle = bundles.constructed().single()
            verify(bundle).putParcelable(anyString(), isNull())
            val options = ArgumentCaptor.forClass(NavOptions::class.java)
            verify(tabController).navigate(eq(R.id.swapsTabFragment), same(bundle), options.capture())
        }
    }
}
