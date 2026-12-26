package io.novafoundation.nova.feature_swap_impl.presentation.common.details

import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.updateLayoutParams
import io.novafoundation.nova.common.utils.dp
import io.novafoundation.nova.common.utils.setVisible
import io.novafoundation.nova.common.view.TableCellView
import io.novafoundation.nova.common.view.TableView
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Action

internal fun TableCellView.applyHistoryTextAppearance() {
    title.setTextAppearance(R.style.TextAppearance_NovaFoundation_Regular_Footnote_Secondary)
    valuePrimary.setTextAppearance(R.style.TextAppearance_NovaFoundation_Regular_Footnote_Primary)
    valueSecondary.setTextAppearance(R.style.TextAppearance_NovaFoundation_Regular_Caption1_Secondary)
}

internal fun TableCellView.showExchangeId(exchangeId: String?, onAction: (Action.CopyExchangeId) -> Unit) {
    applyHistoryTextAppearance()
    showSwapDetailValue(
        primary = exchangeId,
        copyable = true,
        onClick = exchangeId?.let { id -> { onAction(Action.CopyExchangeId(id)) } },
    )
}

internal fun TableView.showRows(rows: List<SwapHistoryDetailsModel.Row>, onAction: (SwapHistoryDetailsModel.Action) -> Unit) {
    removeAllViews()
    setVisible(rows.isNotEmpty())
    rows.forEach { row ->
        val cell = TableCellView.createTableCellView(context).apply {
            applyHistoryTextAppearance()
            setTitle(row.title)
            row.icon?.let { icon ->
                setImage(icon)
                image.updateLayoutParams<ConstraintLayout.LayoutParams> {
                    width = 16.dp(context)
                    height = 16.dp(context)
                    marginStart = 8.dp(context)
                }
            }
            showSwapDetailValue(
                primary = row.value,
                secondary = row.secondary,
                copyable = row.action is Action.CopyExchangeId,
                onClick = row.action?.let { action -> { onAction(action) } },
            )
        }
        addView(cell)
    }
}
