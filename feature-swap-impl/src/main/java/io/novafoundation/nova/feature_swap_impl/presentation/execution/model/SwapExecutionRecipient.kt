package io.novafoundation.nova.feature_swap_impl.presentation.execution.model

import android.graphics.drawable.Drawable

internal class SwapExecutionRecipient(
    val address: String,
    val primary: String,
    val secondary: String?,
    val icon: Drawable?,
)
