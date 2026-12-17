package io.novafoundation.nova.feature_swap_impl.presentation.common.details

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.core.view.isVisible
import io.novafoundation.nova.common.utils.dp
import io.novafoundation.nova.common.utils.inflater
import io.novafoundation.nova.common.utils.setBackgroundTintRes
import io.novafoundation.nova.common.utils.setImageTintRes
import io.novafoundation.nova.common.utils.setTextColorRes
import io.novafoundation.nova.common.utils.setTextOrHide
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.databinding.ItemSwapTimelineStageBinding
import java.text.NumberFormat

internal class SwapStageView(context: Context) : FrameLayout(context) {

    private val binder = ItemSwapTimelineStageBinding.inflate(inflater(), this, true)

    private val spinnerAnimator = ObjectAnimator.ofFloat(binder.swapStageIcon, View.ROTATION, 0f, 360f).apply {
        duration = 1_200L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
    }

    private var status = SwapStageStatus.UPCOMING

    init {
        layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isFocusable = true
    }

    fun setModel(model: SwapStageModel, index: Int) {
        status = model.status
        binder.swapStageTitle.text = model.title
        binder.swapStageSubtitle.setTextOrHide(model.subtitle)
        contentDescription = listOfNotNull(model.title, model.subtitle, statusDescription()).joinToString(", ")
        binder.swapStageNumber.isVisible = status == SwapStageStatus.UPCOMING || status == SwapStageStatus.ON_HOLD
        binder.swapStageIndicator.background = null
        binder.swapStageIndicator.backgroundTintList = null
        binder.swapStageIcon.setPadding(0, 0, 0, 0)
        binder.swapStageIcon.setImageTintRes(null)
        binder.swapStageIcon.setImageDrawable(null)

        when (status) {
            SwapStageStatus.COMPLETED -> {
                setCircle(R.color.icon_positive)
                setGlyph(R.drawable.ic_checkmark_16)
            }
            SwapStageStatus.ACTIVE -> binder.swapStageIcon.setImageResource(R.drawable.ic_swap_stage_spinner)
            SwapStageStatus.UPCOMING -> {
                setCircle(R.color.swap_stage_neutral_background)
                binder.swapStageNumber.text = NumberFormat.getIntegerInstance().format(index + 1)
                binder.swapStageNumber.setTextColorRes(R.color.text_secondary)
            }
            SwapStageStatus.FAILED -> {
                setCircle(R.color.icon_negative)
                setGlyph(R.drawable.ic_close)
            }
            SwapStageStatus.ON_HOLD -> {
                setCircle(R.color.warning_block_background)
                binder.swapStageNumber.setText(R.string.swap_stage_attention)
                binder.swapStageNumber.setTextColorRes(R.color.text_warning)
            }
            SwapStageStatus.REFUNDED -> binder.swapStageIcon.setImageResource(R.drawable.ic_swap_stage_refund)
            SwapStageStatus.UNKNOWN -> {
                setCircle(R.color.warning_block_background)
                setGlyph(R.drawable.ic_warning_filled, R.color.icon_warning)
            }
        }
        binder.swapStageTitle.setTextColorRes(titleColor())
        updateSpinner()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateSpinner()
    }

    override fun onDetachedFromWindow() {
        spinnerAnimator.cancel()
        binder.swapStageIcon.rotation = 0f
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow) updateSpinner()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (isAttachedToWindow) updateSpinner()
    }

    private fun setCircle(@ColorRes color: Int) {
        binder.swapStageIndicator.setBackgroundResource(R.drawable.bg_common_circle)
        binder.swapStageIndicator.setBackgroundTintRes(color)
    }

    private fun setGlyph(@DrawableRes icon: Int, @ColorRes tint: Int = R.color.icon_primary) {
        binder.swapStageIcon.setImageResource(icon)
        binder.swapStageIcon.setImageTintRes(tint)
        val inset = 5.dp
        binder.swapStageIcon.setPadding(inset, inset, inset, inset)
    }

    @ColorRes
    private fun titleColor(): Int = when (status) {
        SwapStageStatus.FAILED -> R.color.text_negative
        SwapStageStatus.ON_HOLD, SwapStageStatus.UNKNOWN -> R.color.text_warning
        SwapStageStatus.UPCOMING -> R.color.text_secondary
        SwapStageStatus.COMPLETED, SwapStageStatus.ACTIVE, SwapStageStatus.REFUNDED -> R.color.text_primary
    }

    private fun statusDescription(): String {
        val description = when (status) {
            SwapStageStatus.COMPLETED -> R.string.common_completed
            SwapStageStatus.ACTIVE -> R.string.swap_stage_active
            SwapStageStatus.UPCOMING -> R.string.swap_history_not_started
            SwapStageStatus.FAILED -> R.string.common_failed
            SwapStageStatus.ON_HOLD -> R.string.swap_history_on_hold
            SwapStageStatus.REFUNDED -> R.string.swap_external_refunded
            SwapStageStatus.UNKNOWN -> R.string.swap_execution_unknown_title
        }
        return context.getString(description)
    }

    private fun updateSpinner() {
        val animate = status == SwapStageStatus.ACTIVE && isShown && windowVisibility == VISIBLE && isAttachedToWindow
        if (animate) {
            if (!spinnerAnimator.isStarted) spinnerAnimator.start()
        } else {
            spinnerAnimator.cancel()
            binder.swapStageIcon.rotation = 0f
        }
    }
}
