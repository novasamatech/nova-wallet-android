package io.novafoundation.nova.feature_swap_impl.presentation.history

import android.view.ViewGroup
import io.novafoundation.nova.common.list.BaseGroupedDiffCallback
import io.novafoundation.nova.common.list.GroupedListAdapter
import io.novafoundation.nova.common.list.GroupedListHolder
import io.novafoundation.nova.common.databinding.ItemTextHeaderBinding
import io.novafoundation.nova.common.utils.inflater
import io.novafoundation.nova.common.utils.setTextOrHide
import io.novafoundation.nova.feature_swap_impl.databinding.ItemSwapHistoryBinding

class SwapHistoryAdapter(private val handler: Handler) : GroupedListAdapter<SwapHistoryDay, SwapHistoryItemModel>(SwapHistoryDiffCallback()) {

    interface Handler {

        fun onOperationClicked(item: SwapHistoryItemModel)
    }

    override fun createGroupViewHolder(parent: ViewGroup): GroupedListHolder = DayHolder(ItemTextHeaderBinding.inflate(parent.inflater(), parent, false))

    override fun createChildViewHolder(parent: ViewGroup): GroupedListHolder {
        return ViewHolder(binder = ItemSwapHistoryBinding.inflate(parent.inflater(), parent, false), handler = handler)
    }

    override fun bindGroup(holder: GroupedListHolder, group: SwapHistoryDay) {
        (holder as DayHolder).bind(group)
    }

    override fun bindChild(holder: GroupedListHolder, child: SwapHistoryItemModel) {
        (holder as ViewHolder).bind(child)
    }

    private class DayHolder(private val binder: ItemTextHeaderBinding) : GroupedListHolder(binder.root) {

        fun bind(day: SwapHistoryDay) {
            binder.textHeader.text = day.label
        }
    }

    class ViewHolder(
        private val binder: ItemSwapHistoryBinding,
        private val handler: Handler,
    ) : GroupedListHolder(binder.root) {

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

private class SwapHistoryDiffCallback : BaseGroupedDiffCallback<SwapHistoryDay, SwapHistoryItemModel>(SwapHistoryDay::class.java) {

    override fun areGroupItemsTheSame(oldItem: SwapHistoryDay, newItem: SwapHistoryDay): Boolean = oldItem.startOfDay == newItem.startOfDay

    override fun areGroupContentsTheSame(oldItem: SwapHistoryDay, newItem: SwapHistoryDay): Boolean = oldItem == newItem

    override fun areChildItemsTheSame(oldItem: SwapHistoryItemModel, newItem: SwapHistoryItemModel): Boolean = oldItem.id == newItem.id

    override fun areChildContentsTheSame(oldItem: SwapHistoryItemModel, newItem: SwapHistoryItemModel): Boolean = oldItem == newItem
}
