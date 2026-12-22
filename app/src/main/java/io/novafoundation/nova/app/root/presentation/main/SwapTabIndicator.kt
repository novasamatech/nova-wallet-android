package io.novafoundation.nova.app.root.presentation.main

import android.graphics.Rect
import android.view.View
import androidx.core.view.MenuItemCompat
import com.google.android.material.bottomnavigation.BottomNavigationView
import io.novafoundation.nova.app.R
import io.novafoundation.nova.common.utils.dp
import io.novafoundation.nova.common.utils.getDrawableCompat

internal class SwapTabIndicator(private val navigationBar: BottomNavigationView) {

    private val context = navigationBar.context

    private val dot = context.getDrawableCompat(R.drawable.bg_swap_ready_dot)

    private val iconBounds = Rect()

    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> positionDot() }

    fun setVisible(visible: Boolean) {
        if (visible) {
            navigationBar.addOnLayoutChangeListener(layoutListener)
            positionDot()
            navigationBar.overlay.add(dot)
        } else {
            navigationBar.removeOnLayoutChangeListener(layoutListener)
            navigationBar.overlay.remove(dot)
        }

        val item = navigationBar.menu.findItem(R.id.swapsTabFragment)
        val description = if (visible) R.string.swap_tab_ready_description else R.string.tabbar_swaps_title
        MenuItemCompat.setContentDescription(item, context.getString(description))
    }

    private fun positionDot() {
        val item = navigationBar.findViewById<View>(R.id.swapsTabFragment) ?: return
        val icon = item.findViewById<View>(com.google.android.material.R.id.icon) ?: return
        icon.getDrawingRect(iconBounds)
        navigationBar.offsetDescendantRectToMyCoords(icon, iconBounds)
        val overhang = 4.dp(context)
        val left = if (navigationBar.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
            iconBounds.left - overhang
        } else {
            iconBounds.right + overhang - dot.intrinsicWidth
        }
        val top = (iconBounds.top - 6.dp(context)).coerceAtLeast(0)
        dot.setBounds(left, top, left + dot.intrinsicWidth, top + dot.intrinsicHeight)
    }
}
