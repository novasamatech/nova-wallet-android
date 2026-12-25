package io.novafoundation.nova.feature_wallet_api.presentation.view.swap

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.util.AttributeSet
import android.view.View
import androidx.annotation.DrawableRes
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.setPadding
import io.novafoundation.nova.common.utils.inflater
import io.novafoundation.nova.common.utils.letOrHide
import io.novafoundation.nova.common.utils.setVisible
import io.novafoundation.nova.feature_wallet_api.R
import io.novafoundation.nova.feature_wallet_api.databinding.ViewSwapAssetsBinding

class SwapAssetsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ConstraintLayout(context, attrs, defStyleAttr) {

    private val binder = ViewSwapAssetsBinding.inflate(inflater(), this)

    private val cutoutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }

    private var arrowCutoutEnabled = false

    fun setCardBackgroundResource(@DrawableRes background: Int) {
        binder.viewSwapAssetsIn.setBackgroundResource(background)
        binder.viewSwapAssetsOut.setBackgroundResource(background)
    }

    /**
     * Arrow shared by all swap screens. Its circle is cut out of the cards, so it always matches the screen background,
     * which is a gradient that stays in place while the cards scroll.
     * Screens that reuse this view for other operations keep the default arrow.
     */
    fun applySwapArrowStyle() {
        arrowCutoutEnabled = true
        binder.viewSwapAssetsArrow.apply {
            background = null
            imageTintList = null
            setPadding(0)
            setImageResource(R.drawable.ic_swap_pair_arrow)
        }
    }

    fun setModel(model: Model) {
        setAssets(model.assetIn, model.assetOut)
    }

    fun setAssets(assetIn: SwapAssetView.Model?, assetOut: SwapAssetView.Model?) {
        binder.viewSwapAssetsIn.letOrHide(assetIn, ::setAssetIn)
        binder.viewSwapAssetsOut.letOrHide(assetOut, ::setAssetOut)
        binder.viewSwapAssetsArrow.setVisible(assetIn != null && assetOut != null)
    }

    fun setAssetIn(model: SwapAssetView.Model) {
        binder.viewSwapAssetsIn.setModel(model)
    }

    fun setAssetOut(model: SwapAssetView.Model) {
        binder.viewSwapAssetsOut.setModel(model)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (!arrowCutoutEnabled) {
            super.dispatchDraw(canvas)
            return
        }

        // The separate layer makes the cutout clear only the cards, not the screen background below them
        val layer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(layer)
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (arrowCutoutEnabled && child === binder.viewSwapAssetsArrow) {
            canvas.drawArrowCutout(child)
        }

        return super.drawChild(canvas, child, drawingTime)
    }

    private fun Canvas.drawArrowCutout(arrow: View) {
        val centerX = (arrow.left + arrow.right) / 2f
        val centerY = (arrow.top + arrow.bottom) / 2f
        drawCircle(centerX, centerY, arrow.width / 2f, cutoutPaint)
    }

    class Model(
        val assetIn: SwapAssetView.Model,
        val assetOut: SwapAssetView.Model
    )
}
