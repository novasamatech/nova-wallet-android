package io.novafoundation.nova.feature_swap_impl.presentation.history

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.Guideline
import androidx.core.view.ViewCompat
import androidx.core.view.updateLayoutParams
import io.novafoundation.nova.common.list.BaseGroupedDiffCallback
import io.novafoundation.nova.common.list.GroupedListAdapter
import io.novafoundation.nova.common.list.GroupedListHolder
import io.novafoundation.nova.common.databinding.ItemTextHeaderBinding
import io.novafoundation.nova.common.utils.inflater
import io.novafoundation.nova.common.utils.dp
import io.novafoundation.nova.common.utils.letOrHide
import io.novafoundation.nova.common.utils.setImageTintRes
import io.novafoundation.nova.common.utils.setTextColorRes
import io.novafoundation.nova.common.utils.setTextOrHide
import io.novafoundation.nova.common.view.recyclerview.item.OperationListItem
import io.novafoundation.nova.feature_swap_impl.R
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

        init {
            with(binder.textHeader) {
                setTextAppearance(R.style.TextAppearance_NovaFoundation_SemiBold_Caps1)
                setTextColorRes(R.color.text_secondary)
                setPaddingRelative(20.dp(context), 12.dp(context), 16.dp(context), 8.dp(context))
            }
        }

        fun bind(day: SwapHistoryDay) {
            binder.textHeader.text = day.label
        }
    }

    class ViewHolder(
        private val binder: ItemSwapHistoryBinding,
        private val handler: Handler,
    ) : GroupedListHolder(binder.root) {

        init {
            with(binder.root) {
                setIconStyle(OperationListItem.IconStyle.BORDERED_CIRCLE)
                icon.setImageResource(R.drawable.ic_swap_history)
                icon.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                status.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                ViewCompat.setScreenReaderFocusable(this, true)
                arrangeColumns(this)
            }
        }

        fun bind(item: SwapHistoryItemModel) = with(binder) {
            root.header.text = item.title
            root.subHeader.text = item.pair
            root.valuePrimary.text = item.amount
            root.valuePrimary.setTextColorRes(item.amountColor)
            root.status.letOrHide(item.indicator) { indicator ->
                root.status.setImageResource(indicator.icon)
                root.status.setImageTintRes(indicator.tint)
            }
            root.valueSecondary.setTextOrHide(item.date)
            root.contentDescription = listOfNotNull(item.title, item.pair, item.amount, item.status, item.date).joinToString(", ")
            root.setOnClickListener { handler.onOperationClicked(item) }
        }

        private fun arrangeColumns(row: OperationListItem) = with(row) {
            val middle = Guideline(context).apply {
                id = View.generateViewId()
                layoutParams = ConstraintLayout.LayoutParams(0, 0).apply {
                    orientation = ConstraintLayout.LayoutParams.VERTICAL
                    guidePercent = 0.5f
                }
            }
            addView(middle)
            icon.updateLayoutParams<ConstraintLayout.LayoutParams> {
                width = 32.dp(context)
                height = 32.dp(context)
                topMargin = 0
                bottomMargin = 0
            }
            header.updateLayoutParams<ConstraintLayout.LayoutParams> {
                endToStart = middle.id
                marginEnd = 8.dp(context)
                topMargin = 16.dp(context)
            }
            subHeader.updateLayoutParams<ConstraintLayout.LayoutParams> {
                endToStart = middle.id
                marginEnd = 8.dp(context)
                bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
                bottomMargin = 16.dp(context)
            }
            subHeader.ellipsize = TextUtils.TruncateAt.END
            constrainValue(valuePrimary, middle.id)
            constrainValue(valueSecondary, middle.id)
            valueSecondary.updateLayoutParams<ConstraintLayout.LayoutParams> {
                topToBottom = ConstraintLayout.LayoutParams.UNSET
                topToTop = subHeader.id
            }
        }

        private fun constrainValue(view: TextView, startId: Int) {
            view.updateLayoutParams<ConstraintLayout.LayoutParams> {
                width = 0
                startToStart = startId
            }
            view.gravity = Gravity.END
            view.setSingleLine()
            view.ellipsize = TextUtils.TruncateAt.MIDDLE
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
