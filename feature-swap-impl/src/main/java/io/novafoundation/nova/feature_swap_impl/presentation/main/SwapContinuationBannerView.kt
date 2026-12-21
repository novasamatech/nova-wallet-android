package io.novafoundation.nova.feature_swap_impl.presentation.main

import android.content.Context
import android.util.AttributeSet
import android.widget.LinearLayout
import coil.ImageLoader
import io.novafoundation.nova.common.utils.inflater
import io.novafoundation.nova.common.utils.letOrHide
import io.novafoundation.nova.common.utils.setTextOrHide
import io.novafoundation.nova.feature_account_api.presenatation.chain.loadChainIcon
import io.novafoundation.nova.feature_account_api.presenatation.chain.setTokenIcon
import io.novafoundation.nova.feature_swap_impl.databinding.ViewSwapContinuationBannerBinding
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryItemId

class SwapContinuationBannerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    private val binder = ViewSwapContinuationBannerBinding.inflate(inflater(), this)

    internal fun setModelOrHide(
        model: SwapContinuationBannerModel?,
        imageLoader: ImageLoader,
        onClick: (SwapHistoryItemId) -> Unit,
    ) = letOrHide(model) { banner ->
        binder.swapContinuationPair.setTextOrHide(banner.details?.pair)
        binder.swapContinuationIcons.letOrHide(banner.details) { details ->
            binder.swapContinuationToken.setTokenIcon(details.tokenIcon, imageLoader)
            binder.swapContinuationChain.loadChainIcon(details.chainIcon, imageLoader)
        }
        setOnClickListener { onClick(banner.id) }
    }
}
