package io.novafoundation.nova.app.root.navigation.navigators

import androidx.annotation.IdRes
import androidx.navigation.NavBackStackEntry
import io.novafoundation.nova.app.root.navigation.findBackStackEntry
import io.novafoundation.nova.app.root.navigation.navigators.builder.NavigationBuilderRegistry
import io.novafoundation.nova.common.navigation.ReturnableRouter

abstract class BaseNavigator(
    private val navigationHoldersRegistry: NavigationHoldersRegistry
) : ReturnableRouter {

    val currentBackStackEntry
        get() = navigationHoldersRegistry.firstAttachedNavController
            ?.currentBackStackEntry

    val previousBackStackEntry
        get() = navigationHoldersRegistry.firstAttachedNavController
            ?.previousBackStackEntry

    val currentDestination
        get() = navigationHoldersRegistry.firstAttachedNavController
            ?.currentDestination

    /** The entry of [destinationId] in the attached back stack, or null when it is not there. */
    fun findBackStackEntry(@IdRes destinationId: Int): NavBackStackEntry? {
        return navigationHoldersRegistry.firstAttachedNavController?.findBackStackEntry(destinationId)
    }

    override fun back() {
        navigationHoldersRegistry.firstAttachedHolder.executeBack()
    }

    fun finishApp() {
        navigationHoldersRegistry.firstAttachedHolder.finishApp()
    }

    fun navigationBuilder(): NavigationBuilderRegistry {
        return navigationHoldersRegistry.navigationBuilder()
    }
}
