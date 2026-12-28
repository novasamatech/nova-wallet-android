package io.novafoundation.nova.feature_swap_impl.presentation.common.details

import android.view.View
import io.novafoundation.nova.common.utils.dp
import io.novafoundation.nova.common.utils.setVisible
import io.novafoundation.nova.common.view.TableCellView
import io.novafoundation.nova.feature_swap_impl.R

internal fun TableCellView.showSwapDetailValue(
    primary: CharSequence?,
    secondary: CharSequence? = null,
    copyable: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    setVisible(primary != null)
    showValue(primary ?: "", secondary.takeIf { primary != null })
    setPrimaryValueStyle(TableCellView.FieldStyle.PRIMARY)
    if (copyable) {
        valuePrimary.setSingleLine(false)
        valuePrimary.ellipsize = null
        valuePrimary.textAlignment = View.TEXT_ALIGNMENT_VIEW_END
    }
    val actionIcon = if (copyable) R.drawable.ic_copy_outline else R.drawable.ic_info
    val tint = if (copyable) R.color.icon_primary else R.color.icon_secondary
    setPrimaryValueEndIcon(actionIcon.takeIf { primary != null && onClick != null }, tint)
    setOnValueClickListener(null)
    val listener = onClick?.takeIf { primary != null }
    setOnClickListener(listener?.let { action -> View.OnClickListener { action() } })
    isClickable = listener != null
    isFocusable = listener != null
    minimumHeight = maxOf(minimumHeight, 48.dp(context))
}
