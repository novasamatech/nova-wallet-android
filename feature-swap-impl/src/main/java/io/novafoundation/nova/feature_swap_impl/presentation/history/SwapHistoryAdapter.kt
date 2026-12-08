package io.novafoundation.nova.feature_swap_impl.presentation.history

import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import io.novafoundation.nova.common.list.BaseListAdapter
import io.novafoundation.nova.common.list.BaseViewHolder
import io.novafoundation.nova.common.utils.inflater
import io.novafoundation.nova.common.utils.setTextOrHide
import io.novafoundation.nova.feature_swap_impl.databinding.ItemSwapHistoryBinding

class SwapHistoryAdapter(private val handler: Handler) : BaseListAdapter<SwapHistoryItemModel, SwapHistoryAdapter.ViewHolder>(SwapHistoryDiffCallback()) {

    interface Handler {

        fun onOperationClicked(item: SwapHistoryItemModel)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        return ViewHolder(ItemSwapHistoryBinding.inflate(parent.inflater(), parent, false), handler)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class ViewHolder(
        private val binder: ItemSwapHistoryBinding,
        private val handler: Handler,
    ) : BaseViewHolder(binder.root) {

        fun bind(item: SwapHistoryItemModel) = with(binder) {
            itemSwapHistoryPair.text = item.pair
            itemSwapHistoryAmount.text = item.amount
            itemSwapHistoryStatus.text = item.status
            itemSwapHistoryDate.setTextOrHide(item.date)
            root.setOnClickListener { handler.onOperationClicked(item) }
        }

        override fun unbind() {
            binder.root.setOnClickListener(null)
        }
    }
}

private class SwapHistoryDiffCallback : DiffUtil.ItemCallback<SwapHistoryItemModel>() {

    override fun areItemsTheSame(oldItem: SwapHistoryItemModel, newItem: SwapHistoryItemModel): Boolean = oldItem.id == newItem.id

    override fun areContentsTheSame(oldItem: SwapHistoryItemModel, newItem: SwapHistoryItemModel): Boolean = oldItem == newItem
}
