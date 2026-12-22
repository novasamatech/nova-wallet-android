package io.novafoundation.nova.feature_wallet_api.presentation.view.swap

import android.content.Context
import android.util.AttributeSet
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.setPadding
import io.novafoundation.nova.common.utils.dp
import io.novafoundation.nova.common.utils.setImageTintRes
import io.novafoundation.nova.common.utils.inflater
import io.novafoundation.nova.common.utils.letOrHide
import io.novafoundation.nova.common.utils.setVisible
import io.novafoundation.nova.common.utils.setBackgroundTintRes
import io.novafoundation.nova.feature_wallet_api.databinding.ViewSwapAssetsBinding

class SwapAssetsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ConstraintLayout(context, attrs, defStyleAttr) {

    private val binder = ViewSwapAssetsBinding.inflate(inflater(), this)

    fun setCardBackgroundResource(@DrawableRes background: Int) {
        binder.viewSwapAssetsIn.setBackgroundResource(background)
        binder.viewSwapAssetsOut.setBackgroundResource(background)
    }

    fun setArrowBackgroundTint(@ColorRes colorRes: Int) {
        binder.viewSwapAssetsArrow.setBackgroundTintRes(colorRes)
    }

    fun setArrowAppearance(@DrawableRes background: Int, @ColorRes iconTint: Int, iconInsetDp: Int) {
        binder.viewSwapAssetsArrow.backgroundTintList = null
        binder.viewSwapAssetsArrow.setBackgroundResource(background)
        binder.viewSwapAssetsArrow.setImageTintRes(iconTint)
        binder.viewSwapAssetsArrow.setPadding(iconInsetDp.dp(context))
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

    class Model(
        val assetIn: SwapAssetView.Model,
        val assetOut: SwapAssetView.Model
    )
}
