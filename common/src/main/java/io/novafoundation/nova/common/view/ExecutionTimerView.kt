package io.novafoundation.nova.common.view

import android.content.Context
import android.os.CountDownTimer
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import android.view.animation.BaseInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.RotateAnimation
import android.widget.TextSwitcher
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import io.novafoundation.nova.common.R
import io.novafoundation.nova.common.databinding.ViewExecutionTimerBinding
import io.novafoundation.nova.common.utils.WithContextExtensions
import io.novafoundation.nova.common.utils.inflater
import io.novafoundation.nova.common.utils.makeGone
import io.novafoundation.nova.common.utils.makeInvisible
import io.novafoundation.nova.common.utils.makeVisible
import io.novafoundation.nova.common.utils.setTextColorRes
import kotlin.math.cos
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private const val SECOND_MILLIS = 1000L
private const val HIDE_SCALE = 0.7f

class ExecutionTimerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ConstraintLayout(context, attrs, defStyleAttr), WithContextExtensions by WithContextExtensions(context) {

    sealed interface State {

        object Indeterminate : State

        object Success : State

        object Error : State

        class CountdownTimer(
            val duration: Duration,
            val repeatInterval: Duration? = null,
            val indeterminateOnFinish: Boolean = false,
        ) : State
    }

    private val binder = ViewExecutionTimerBinding.inflate(inflater(), this)

    private val slideTopInAnimation = AnimationUtils.loadAnimation(context, R.anim.fade_slide_bottom_in)

    private val slideTopOutAnimation = AnimationUtils.loadAnimation(context, R.anim.fade_slide_bottom_out)

    private var currentTimer: CountDownTimer? = null

    private var pendingTimerStart: Runnable? = null

    init {
        setupTimerSwitcher()
    }

    fun setState(state: State) {
        stopTimer()
        clearAnimations()

        when (state) {
            State.Success -> {
                hideTimerWithAnimation()
                binder.executionResult.setImageResource(R.drawable.ic_execution_result_success)
                binder.executionResult.fadeInWithScale()
            }

            State.Error -> {
                hideTimerWithAnimation()
                binder.executionResult.setImageResource(R.drawable.ic_execution_result_error)
                binder.executionResult.fadeInWithScale()
            }

            State.Indeterminate -> {
                showProgressWithAnimation()
                hideCountdown()
            }

            is State.CountdownTimer -> {
                showProgressWithAnimation()
                binder.executionBackground.makeVisible()
                binder.executionTimeSwitcher.fadeInWithScale()
                binder.executionTimeSeconds.fadeInWithScale()

                // We add delay to match progress animation perfectly
                // Text should be switched in the middle of a progress animation with small offset
                val middleOfAnimation = SECOND_MILLIS / 2
                val switchAnimationOffset = slideTopOutAnimation.duration / 2
                val delay = middleOfAnimation - switchAnimationOffset
                val repeatInterval = state.repeatInterval?.takeIf { it.isPositive() }
                val duration = if (state.duration.isPositive()) state.duration else repeatInterval ?: state.duration
                currentTimer = countdownTimer(duration, repeatInterval, state.indeterminateOnFinish)
                runTimerWithDelay(delay, currentTimer!!)
            }
        }
    }

    private fun countdownTimer(duration: Duration, repeatInterval: Duration?, indeterminateOnFinish: Boolean = false): CountDownTimer {
        return CountdownSwitcherTimer(binder.executionTimeSwitcher, duration, repeatInterval != null) {
            if (repeatInterval != null) {
                currentTimer = countdownTimer(repeatInterval, repeatInterval).also { it.start() }
            } else if (indeterminateOnFinish) {
                hideCountdown()
            }
        }
    }

    private fun hideCountdown() {
        binder.executionBackground.makeInvisible()
        binder.executionTimeSwitcher.makeGone()
        binder.executionTimeSeconds.makeGone()
    }

    private fun hideTimerWithAnimation() {
        binder.executionBackground.makeVisible()
        binder.executionProgress.fadeOut()
        binder.executionTimeSwitcher.fadeOutWithScale()
        binder.executionTimeSeconds.fadeOutWithScale()
    }

    private fun showProgressWithAnimation() {
        binder.executionResult.fadeOutWithScale()
        binder.executionProgress.fadeIn()
        binder.executionProgress.runInfinityRotationAnimation()
    }

    private fun runTimerWithDelay(
        delay: Long,
        timer: CountDownTimer
    ) {
        pendingTimerStart = Runnable { timer.start() }
            .also { postDelayed(it, delay) }
    }

    fun stopTimer() {
        binder.executionProgress.clearAnimation()
        pendingTimerStart?.let(::removeCallbacks)
        pendingTimerStart = null
        currentTimer?.cancel()
        currentTimer = null
    }

    override fun onDetachedFromWindow() {
        stopTimer()
        clearAnimations()
        super.onDetachedFromWindow()
    }

    private fun clearAnimations() {
        listOf(binder.executionProgress, binder.executionResult, binder.executionTimeSwitcher, binder.executionTimeSeconds).forEach { view ->
            view.animate().cancel()
            view.clearAnimation()
        }
    }

    private fun setupTimerSwitcher() {
        binder.executionTimeSwitcher.setFactory {
            val textView = TextView(
                context,
                null,
                0,
                R.style.TextAppearance_NovaFoundation_Bold_Title3
            )
            textView.setGravity(Gravity.CENTER)
            textView.setTextColorRes(R.color.text_primary)
            textView.includeFontPadding = false
            textView
        }

        binder.executionTimeSwitcher.inAnimation = slideTopInAnimation
        binder.executionTimeSwitcher.outAnimation = slideTopOutAnimation
    }

    private fun View.runInfinityRotationAnimation() {
        val anim = RotateAnimation(
            0f,
            -360f,
            Animation.RELATIVE_TO_SELF,
            0.5f,
            Animation.RELATIVE_TO_SELF,
            0.5f
        )

        anim.duration = SECOND_MILLIS
        anim.repeatCount = Animation.INFINITE
        anim.interpolator = StartSpeedAccelerateDecelerateInterpolator()
        startAnimation(anim)
    }

    private fun View.fadeOut() {
        animate()
            .alpha(0f)
            .setDuration(400).withEndAction { makeGone() }
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun View.fadeIn() {
        alpha = 0f
        makeVisible()
        animate()
            .alpha(1f)
            .setDuration(400)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun View.fadeOutWithScale() {
        animate()
            .alpha(0f)
            .scaleX(HIDE_SCALE)
            .scaleY(HIDE_SCALE)
            .setDuration(400).withEndAction { makeGone() }
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun View.fadeInWithScale() {
        scaleX = HIDE_SCALE
        scaleY = HIDE_SCALE
        alpha = 0f
        makeVisible()
        animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(400)
            .setInterpolator(OvershootInterpolator())
            .start()
    }
}

private class StartSpeedAccelerateDecelerateInterpolator : BaseInterpolator() {

    override fun getInterpolation(input: Float): Float {
        val speed = 0.085 // A constant
        val result = input + cos((input * 2 * Math.PI) + Math.PI / 2) * speed
        return result.toFloat()
    }
}

private class CountdownSwitcherTimer(
    val switcher: TextSwitcher,
    duration: Duration,
    private val keepsWaiting: Boolean,
    private val onFinished: () -> Unit
) :
    CountDownTimer(
        duration.inWholeMilliseconds + SECOND_MILLIS,
        // Add a seconds to show max value to user
        SECOND_MILLIS
    ) {

    init {
        switcher.setText(duration.inWholeSeconds.toString())
    }

    override fun onTick(millisUntilFinished: Long) {
        val duration = millisUntilFinished.milliseconds
        val seconds = (if (keepsWaiting) duration.inWholeSeconds.coerceAtLeast(1) else duration.inWholeSeconds).toString()

        if (shouldPlayAnimation(seconds)) {
            switcher.setText(seconds)
        }
    }

    override fun onFinish() {
        onFinished()
    }

    private fun shouldPlayAnimation(seconds: String): Boolean {
        val currentTextView = switcher.currentView as? TextView ?: return true

        return currentTextView.text != seconds
    }
}
