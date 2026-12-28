package io.novafoundation.nova.feature_assets.presentation.swap.asset

import android.content.Context
import android.os.Bundle
import android.view.Gravity
import androidx.core.view.setPadding
import io.novafoundation.nova.common.view.bottomSheet.ActionNotAllowedBottomSheet
import io.novafoundation.nova.feature_assets.R

internal class SwapAccountWarningBottomSheet(
    context: Context,
    private val warning: SwapAccountWarning,
    onDismiss: () -> Unit,
) : ActionNotAllowedBottomSheet(context, onDismiss) {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        titleView.gravity = Gravity.CENTER
        titleView.text = warning.title
        subtitleView.text = warning.message

        // The key has its own opacity. The two device marks use different vector viewports.
        when (warning.icon) {
            R.drawable.ic_key_missing -> applySolidIconStyle(warning.icon, tint = null)
            R.drawable.ic_parity_signer -> {
                applySolidIconStyle(warning.icon, tint = null)
                iconView.setPadding(19.dp)
            }
            R.drawable.ic_ledger -> {
                applySolidIconStyle(warning.icon)
                iconView.setPadding(16.dp)
            }
            else -> applySolidIconStyle(warning.icon)
        }
    }
}
