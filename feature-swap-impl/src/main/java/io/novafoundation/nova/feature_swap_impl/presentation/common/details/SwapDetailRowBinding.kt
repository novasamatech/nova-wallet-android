package io.novafoundation.nova.feature_swap_impl.presentation.common.details

import android.view.View
import androidx.annotation.DrawableRes
import io.novafoundation.nova.common.utils.dp
import io.novafoundation.nova.common.utils.setVisible
import io.novafoundation.nova.common.view.TableCellView
import io.novafoundation.nova.feature_swap_impl.R

internal fun TableCellView.showSwapDetailValue(
    primary: CharSequence?,
    secondary: CharSequence? = null,
    @DrawableRes actionIcon: Int = R.drawable.ic_info,
    onClick: (() -> Unit)? = null,
) {
    setVisible(primary != null)
    showValue(primary ?: "", secondary.takeIf { primary != null })
    setPrimaryValueStyle(TableCellView.FieldStyle.PRIMARY)
    setPrimaryValueEndIcon(actionIcon.takeIf { primary != null && onClick != null }, R.color.icon_secondary)
    setOnValueClickListener(null)
    val listener = onClick?.takeIf { primary != null }
    setOnClickListener(listener?.let { action -> View.OnClickListener { action() } })
    isClickable = listener != null
    isFocusable = listener != null
    minimumHeight = maxOf(minimumHeight, 48.dp(context))
}
