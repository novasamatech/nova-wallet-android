package io.novafoundation.nova.app.root.navigation.navigators.swap

import androidx.navigation.NavController
import androidx.navigation.NavOptions
import io.novafoundation.nova.app.R
import io.novafoundation.nova.app.root.navigation.navigators.BaseNavigator
import io.novafoundation.nova.app.root.navigation.navigators.NavigationHoldersRegistry
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_swap_impl.presentation.main.SwapTabFragment

class SwapTabNavigator(registry: NavigationHoldersRegistry) : BaseNavigator(registry) {

    private var tabNavController: NavController? = null

    /** The tab selected when the controller was last detached; the selection survives a screen opened over main. */
    private var detachedTabId: Int? = null

    private var pendingNavigation: PendingNavigation? = null

    fun attach(navController: NavController) {
        tabNavController = navController
        pendingNavigation?.let { navigation ->
            pendingNavigation = null
            navigateToTab(navController, navigation)
        }
    }

    /** Ignores a controller that is no longer the attached one, so a late detach of an old view keeps the new one. */
    fun detach(navController: NavController) {
        if (tabNavController == navController) {
            detachedTabId = navController.currentDestination?.id
            tabNavController = null
        }
    }

    fun openSwaps(payload: SwapSettingsPayload? = null) {
        val navigation = PendingNavigation(payload)
        navigationBuilder().action(R.id.back_to_main).navigateInFirstAttachedContext()
        val controller = tabNavController
        if (controller == null) {
            pendingNavigation = navigation
        } else {
            navigateToTab(controller, navigation)
        }
    }

    fun isSwapsTabSelected(): Boolean {
        val controller = tabNavController ?: return detachedTabId == R.id.swapsTabFragment

        return controller.isOnSwapsTab()
    }

    private fun navigateToTab(controller: NavController, navigation: PendingNavigation) {
        if (controller.isOnSwapsTab() && navigation.payload == null) return

        val options = NavOptions.Builder()
            .setLaunchSingleTop(true)
            .setPopUpTo(controller.graph.startDestination, false)
            .build()
        controller.navigate(R.id.swapsTabFragment, SwapTabFragment.getBundle(navigation.payload), options)
    }

    private fun NavController.isOnSwapsTab(): Boolean = currentDestination?.id == R.id.swapsTabFragment

    private class PendingNavigation(val payload: SwapSettingsPayload?)
}
