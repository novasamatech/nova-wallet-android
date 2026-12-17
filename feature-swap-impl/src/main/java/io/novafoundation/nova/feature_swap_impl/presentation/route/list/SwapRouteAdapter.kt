package io.novafoundation.nova.feature_swap_impl.presentation.route.list

import android.view.View
import androidx.core.text.buildSpannedString
import io.novafoundation.nova.common.utils.appendEnd
import io.novafoundation.nova.common.utils.appendSpace
import io.novafoundation.nova.common.utils.drawableSpan
import io.novafoundation.nova.common.utils.getDrawableCompat
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import io.novafoundation.nova.common.list.BaseListAdapter
import io.novafoundation.nova.common.list.BaseViewHolder
import io.novafoundation.nova.common.utils.inflater
import io.novafoundation.nova.common.utils.setTextOrHide
import io.novafoundation.nova.common.view.shape.getRoundedCornerDrawable
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.databinding.ItemRouteSwapBinding
import io.novafoundation.nova.feature_swap_impl.databinding.ItemRouteTransferBinding
import io.novafoundation.nova.feature_swap_impl.presentation.route.model.SwapRouteItemModel

class SwapRouteAdapter : BaseListAdapter<SwapRouteItemModel, SwapRouteViewHolder>(SwapRouteDiffCallback()) {

    override fun onBindViewHolder(holder: SwapRouteViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is SwapRouteItemModel.Swap -> (holder as SwapRouteSwapViewHolder).bind(item)
            is SwapRouteItemModel.Transfer -> (holder as SwapRouteTransferViewHolder).bind(item)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SwapRouteViewHolder {
        return when (viewType) {
            R.layout.item_route_swap -> SwapRouteSwapViewHolder(ItemRouteSwapBinding.inflate(parent.inflater(), parent, false))
            R.layout.item_route_transfer -> SwapRouteTransferViewHolder(ItemRouteTransferBinding.inflate(parent.inflater(), parent, false))
            else -> error("Unknown viewType: $viewType")
        }
    }

    override fun getItemViewType(position: Int): Int {
        return when (getItem(position)) {
            is SwapRouteItemModel.Swap -> R.layout.item_route_swap
            is SwapRouteItemModel.Transfer -> R.layout.item_route_transfer
        }
    }
}

sealed class SwapRouteViewHolder(itemView: View) : BaseViewHolder(itemView) {

    init {
        with(itemView) {
            background = context.getRoundedCornerDrawable(R.color.input_background)
        }
    }
}

class SwapRouteTransferViewHolder(private val binder: ItemRouteTransferBinding) : SwapRouteViewHolder(binder.root) {

    private val arrow = itemView.context.getDrawableCompat(R.drawable.ic_arrow_right).mutate().apply {
        setBounds(0, 0, intrinsicWidth, intrinsicHeight)
        setTint(itemView.context.getColor(R.color.icon_secondary))
    }

    fun bind(model: SwapRouteItemModel.Transfer) = with(binder) {
        itemRouteTransferAmount.setModel(model.amount)
        itemRouteTransferFee.setTextOrHide(model.detail)
        itemRouteTransferFee.contentDescription = model.fullRecipient ?: model.detail
        itemRouteTransferRoute.text = buildSpannedString {
            append(model.originChainName)
            appendSpace()
            appendEnd(drawableSpan(arrow))
            appendSpace()
            append(model.destinationChainName)
        }
        itemRouteTransferRoute.contentDescription = root.context.getString(R.string.swap_history_pair, model.originChainName, model.destinationChainName)
    }

    override fun unbind() {}
}

class SwapRouteSwapViewHolder(private val binder: ItemRouteSwapBinding) : SwapRouteViewHolder(binder.root) {

    fun bind(model: SwapRouteItemModel.Swap) = with(binder) {
        itemRouteSwapTitle.text = model.title
        itemRouteSwapAmountFrom.setModel(model.amountFrom)
        itemRouteSwapAmountTo.setModel(model.amountTo)
        itemRouteSwapFee.setTextOrHide(model.detail)
        itemRouteSwapChain.text = model.chain
    }

    override fun unbind() {}
}

private class SwapRouteDiffCallback : DiffUtil.ItemCallback<SwapRouteItemModel>() {

    override fun areItemsTheSame(oldItem: SwapRouteItemModel, newItem: SwapRouteItemModel): Boolean {
        return oldItem.id == newItem.id
    }

    override fun areContentsTheSame(oldItem: SwapRouteItemModel, newItem: SwapRouteItemModel): Boolean {
        return oldItem == newItem
    }
}
