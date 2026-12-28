package io.novafoundation.nova.feature_swap_impl.presentation.common.details

import android.content.Context
import android.os.Bundle
import android.os.Parcelable
import android.util.AttributeSet
import android.view.View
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
import io.novafoundation.nova.feature_swap_impl.databinding.ViewSwapPartBinding
import io.novafoundation.nova.feature_swap_impl.databinding.ViewSwapTimelineBinding
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.SwapBreakdownPayload
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Action

class SwapTimelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    private companion object {
        const val SUPER_STATE = "SwapTimelineView.superState"

        const val PARTS_EXPANDED = "SwapTimelineView.partsExpanded"

        const val COMPLETED_EXPANDED = "SwapTimelineView.completedExpanded"
    }

    private val binder = ViewSwapTimelineBinding.inflate(inflater(), this)

    private val cards = mutableListOf<ViewSwapPartBinding>()

    private var expansion = Bundle()

    private var restoringExpansion = false

    init {
        orientation = VERTICAL
        binder.swapTimelineStages.setBackgroundResource(R.drawable.bg_swap_timeline_card)
        binder.swapTimelineCompleted.setCallback { updateExpansionDescription() }
        updateExpansionDescription()
    }

    internal fun setParts(
        parts: List<SwapPartModel>,
        onRoute: (SwapBreakdownPayload.History) -> Unit,
        onAction: (Action) -> Unit,
    ) {
        binder.swapTimelineCompleted.isVisible = false
        binder.swapTimelineStages.isVisible = false
        isVisible = parts.isNotEmpty()
        trimCards(parts.size)
        parts.forEachIndexed { index, part ->
            val card = cards.getOrNull(index) ?: addCard(index)
            val key = with(part.breakdown) { "$firstStep-$lastStep" }
            card.root.tag = key
            card.root.setCallback { state ->
                updateExpansionDescription(card.swapPartHeader, state)
                if (!restoringExpansion) {
                    val expanded = state == ExpandableViewState.EXPANDED
                    expansion.putBoolean(key, expanded)
                }
            }
            restoreExpansion(card, defaultExpanded = index == parts.lastIndex && part.header.status != SwapStageStatus.UPCOMING)
            val header = card.swapPartStage.getChildAt(0) as SwapStageView
            header.setModel(part.header, index, time = part.time)
            card.swapPartHeader.contentDescription = listOfNotNull(header.contentDescription, part.time).joinToString(", ")
            card.swapPartRoute.setSwapRouteModel(part.route)
            card.swapPartRoute.setOnClickListener { onRoute(part.breakdown) }
            card.swapPartRows.showRows(part.rows, onAction)
            val stages = card.swapPartStages
            stages.children.drop(part.stages.size).toList().forEach(stages::removeView)
            part.stages.forEachIndexed { position, stage ->
                val row = stages.getChildAt(position) as? SwapStageView ?: SwapStageView(context, compact = true).also(stages::addView)
                row.setModel(stage, position)
            }
        }
    }

    private fun restoreExpansion(card: ViewSwapPartBinding, defaultExpanded: Boolean) {
        val expanded = expansion.getBoolean(card.root.tag as String, defaultExpanded)
        restoringExpansion = true
        try {
            if (expanded) card.root.expandImmediate() else card.root.collapseImmediate()
        } finally {
            restoringExpansion = false
        }
    }

    private fun trimCards(size: Int) {
        while (cards.size > size) removeView(cards.removeAt(cards.lastIndex).root)
    }

    private fun addCard(index: Int): ViewSwapPartBinding {
        val card = ViewSwapPartBinding.inflate(inflater(), this, false)
        cards.add(card)
        addView(card.root)
        card.root.updateLayoutParams<LayoutParams> { topMargin = if (index > 0) 12.dp else 0 }
        card.swapPartStage.addView(
            SwapStageView(context).apply { isFocusable = false },
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT,
        )
        return card
    }

    fun setProgress(completed: SwapCompletedOperationsModel?, stages: List<SwapStageModel>) {
        trimCards(0)
        isVisible = completed != null || stages.isNotEmpty()
        binder.swapTimelineCompleted.isVisible = completed != null
        completed?.let { model ->
            binder.swapTimelineCompletedTitle.text = model.title
            binder.swapTimelineCompletedSummary.setTextOrHide(model.summary)
            binder.swapTimelineCompletedTime.setTextOrHide(model.time)
            binder.swapTimelineCompletedHeader.contentDescription = listOfNotNull(model.title, model.summary, model.time).joinToString(", ")
        }
        setRows(binder.swapTimelineCompletedRows, completed?.operations.orEmpty())
        setRows(binder.swapTimelineStages, stages)
        binder.swapTimelineStages.updateLayoutParams<LayoutParams> {
            topMargin = if (completed != null && stages.isNotEmpty()) 12.dp else 0
        }
    }

    override fun onSaveInstanceState(): Parcelable = Bundle().apply {
        putParcelable(SUPER_STATE, super.onSaveInstanceState())
        putBundle(PARTS_EXPANDED, expansion)
        putBoolean(COMPLETED_EXPANDED, binder.swapTimelineCompleted.currentState() == ExpandableViewState.EXPANDED)
    }

    override fun onRestoreInstanceState(state: Parcelable) {
        if (state is Bundle) {
            super.onRestoreInstanceState(state.getParcelableCompat<Parcelable>(SUPER_STATE))
            expansion = state.getBundle(PARTS_EXPANDED) ?: Bundle()
            cards.forEach { card ->
                restoreExpansion(card, defaultExpanded = card.root.currentState() == ExpandableViewState.EXPANDED)
            }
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

    private fun updateExpansionDescription(
        header: View = binder.swapTimelineCompletedHeader,
        state: ExpandableViewState = binder.swapTimelineCompleted.currentState(),
    ) {
        val expanded = state == ExpandableViewState.EXPANDED
        val description = if (expanded) R.string.swap_operations_expanded else R.string.swap_operations_collapsed
        ViewCompat.setStateDescription(header, context.getString(description))
    }
}
