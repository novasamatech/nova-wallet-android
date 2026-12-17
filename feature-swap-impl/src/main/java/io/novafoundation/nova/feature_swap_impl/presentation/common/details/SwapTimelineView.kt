package io.novafoundation.nova.feature_swap_impl.presentation.common.details

import android.content.Context
import android.os.Bundle
import android.os.Parcelable
import android.util.AttributeSet
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import io.novafoundation.nova.common.utils.dp
import io.novafoundation.nova.common.utils.getParcelableCompat
import io.novafoundation.nova.common.utils.inflater
import io.novafoundation.nova.common.utils.setTextOrHide
import io.novafoundation.nova.common.view.ExpandableViewState
import io.novafoundation.nova.common.view.TableView
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.databinding.ViewSwapTimelineBinding

class SwapTimelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    private companion object {
        const val SUPER_STATE = "SwapTimelineView.superState"

        const val COMPLETED_EXPANDED = "SwapTimelineView.completedExpanded"
    }

    private val binder = ViewSwapTimelineBinding.inflate(inflater(), this)

    init {
        orientation = VERTICAL
        binder.swapTimelineStages.setBackgroundResource(R.drawable.bg_swap_timeline_card)
        binder.swapTimelineCompleted.setCallback { updateExpansionDescription() }
        updateExpansionDescription()
    }

    fun setStageDividersVisible(visible: Boolean) {
        binder.swapTimelineStages.dividersVisible = visible
    }

    fun setProgress(completed: SwapCompletedOperationsModel?, stages: List<SwapStageModel>) {
        isVisible = completed != null || stages.isNotEmpty()
        binder.swapTimelineCompleted.isVisible = completed != null
        completed?.let { model ->
            binder.swapTimelineCompletedTitle.text = model.title
            binder.swapTimelineCompletedSummary.setTextOrHide(model.summary)
            binder.swapTimelineCompletedHeader.contentDescription = listOf(model.title, model.summary).joinToString(", ")
        }
        setRows(binder.swapTimelineCompletedRows, completed?.operations.orEmpty())
        setRows(binder.swapTimelineStages, stages)
        binder.swapTimelineStages.updateLayoutParams<LayoutParams> {
            topMargin = if (completed != null && stages.isNotEmpty()) 12.dp else 0
        }
    }

    override fun onSaveInstanceState(): Parcelable = Bundle().apply {
        putParcelable(SUPER_STATE, super.onSaveInstanceState())
        putBoolean(COMPLETED_EXPANDED, binder.swapTimelineCompleted.currentState() == ExpandableViewState.EXPANDED)
    }

    override fun onRestoreInstanceState(state: Parcelable) {
        if (state is Bundle) {
            super.onRestoreInstanceState(state.getParcelableCompat<Parcelable>(SUPER_STATE))
            if (state.getBoolean(COMPLETED_EXPANDED)) {
                binder.swapTimelineCompleted.expandImmediate()
            } else {
                binder.swapTimelineCompleted.collapseImmediate()
            }
        } else {
            super.onRestoreInstanceState(state)
        }
    }

    private fun setRows(table: TableView, models: List<SwapStageModel>) {
        val rows = table.children.filterIsInstance<SwapStageView>().toList()
        rows.drop(models.size).forEach(table::removeView)
        models.forEachIndexed { index, model ->
            val row = rows.getOrNull(index) ?: SwapStageView(context).also(table::addView)
            row.setModel(model, index)
        }
        table.isVisible = models.isNotEmpty()
        table.invalidateChildrenVisibility()
    }

    private fun updateExpansionDescription() {
        val expanded = binder.swapTimelineCompleted.currentState() == ExpandableViewState.EXPANDED
        val description = if (expanded) R.string.swap_operations_expanded else R.string.swap_operations_collapsed
        ViewCompat.setStateDescription(binder.swapTimelineCompletedHeader, context.getString(description))
    }
}
