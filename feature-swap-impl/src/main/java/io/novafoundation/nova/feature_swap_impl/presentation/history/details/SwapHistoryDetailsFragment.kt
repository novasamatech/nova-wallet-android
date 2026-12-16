package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.updateLayoutParams
import io.novafoundation.nova.common.base.BaseFragment
import io.novafoundation.nova.common.di.FeatureUtils
import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.domain.dataOrNull
import io.novafoundation.nova.common.domain.isLoading
import io.novafoundation.nova.common.domain.loadedAndEmpty
import io.novafoundation.nova.common.mixin.impl.observeRetries
import io.novafoundation.nova.common.utils.FragmentPayloadCreator
import io.novafoundation.nova.common.utils.PayloadCreator
import io.novafoundation.nova.common.utils.dp
import io.novafoundation.nova.common.utils.letOrHide
import io.novafoundation.nova.common.utils.payload
import io.novafoundation.nova.common.utils.setDrawableStart
import io.novafoundation.nova.common.utils.setTextColorRes
import io.novafoundation.nova.common.utils.setTextOrHide
import io.novafoundation.nova.common.utils.setVisible
import io.novafoundation.nova.common.view.ButtonState
import io.novafoundation.nova.common.view.TableCellView
import io.novafoundation.nova.common.view.TableView
import io.novafoundation.nova.common.view.bottomSheet.description.observeDescription
import io.novafoundation.nova.common.view.setMessageOrHide
import io.novafoundation.nova.feature_account_api.presenatation.actions.setupExternalActions
import io.novafoundation.nova.feature_swap_api.di.SwapFeatureApi
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.databinding.FragmentSwapHistoryDetailsBinding
import io.novafoundation.nova.feature_swap_impl.di.SwapFeatureComponent
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.showSwapDetailValue

class SwapHistoryDetailsFragment : BaseFragment<SwapHistoryDetailsViewModel, FragmentSwapHistoryDetailsBinding>() {

    companion object : PayloadCreator<SwapHistoryDetailsPayload> by FragmentPayloadCreator()

    override fun createBinding() = FragmentSwapHistoryDetailsBinding.inflate(layoutInflater)

    override fun inject() {
        FeatureUtils.getFeature<SwapFeatureComponent>(requireContext(), SwapFeatureApi::class.java)
            .swapHistoryDetails()
            .create(this, payload())
            .inject(this)
    }

    override fun initViews() {
        binder.swapHistoryDetailsAssets.setArrowBackgroundTint(R.color.swap_pair_arrow_background)
        binder.swapHistoryDetailsAssets.setCardBackgroundResource(R.drawable.bg_swap_timeline_card)
        binder.swapHistoryDetailsTimeline.setStageDividersVisible(false)
        val cards = listOf(binder.swapHistoryDetailsSummary, binder.swapHistoryDetailsAccounts, binder.swapHistoryDetailsTransactions)
        cards.forEach { card ->
            card.dividersVisible = false
            card.setBackgroundResource(R.drawable.bg_swap_timeline_card)
        }
        binder.swapHistoryDetailsRate.applyHistoryTextAppearance()
        binder.swapHistoryDetailsNetworkFee.applyHistoryTextAppearance()
        binder.swapHistoryDetailsClose.setOnClickListener { viewModel.backClicked() }
        binder.swapHistoryDetailsRoute.setOnClickListener { viewModel.routeClicked() }
        binder.swapHistoryDetailsNetworkFee.setOnClickListener { viewModel.networkFeeClicked() }
    }

    override fun subscribe(viewModel: SwapHistoryDetailsViewModel) {
        setupExternalActions(viewModel)
        observeDescription(viewModel)
        observeRetries(viewModel)
        viewModel.details.observeAndResume(::showState)
        viewModel.actionInProgress.observe { binder.swapHistoryDetailsAction.setState(if (it) ButtonState.PROGRESS else ButtonState.NORMAL) }
    }

    override fun onResume() {
        super.onResume()
        viewModel.screenResumed()
    }

    private fun showState(state: ExtendedLoadingState<SwapHistoryDetailsModel?>) {
        binder.swapHistoryDetailsToolbar.setTitle(state.dataOrNull?.date)
        binder.swapHistoryDetailsLoading.setVisible(state.isLoading)
        binder.swapHistoryDetailsMissing.setVisible(state.loadedAndEmpty())
        binder.swapHistoryDetailsContent.setVisible(state.dataOrNull != null)
        binder.swapHistoryDetailsSupport.letOrHide(state.dataOrNull?.support) { support ->
            binder.swapHistoryDetailsSupport.setText(support.label)
            binder.swapHistoryDetailsSupport.setOnClickListener { viewModel.supportClicked(support) }
        }
        binder.swapHistoryDetailsActions.setVisible(state.dataOrNull?.let { it.support != null || it.button != null } == true)
        binder.swapHistoryDetailsAction.letOrHide(state.dataOrNull?.button) { button ->
            binder.swapHistoryDetailsAction.setText(button.label)
            binder.swapHistoryDetailsAction.setOnClickListener { viewModel.actionClicked(button) }
        }
        state.dataOrNull?.let(::showDetails)
    }

    private fun showDetails(model: SwapHistoryDetailsModel) {
        binder.swapHistoryDetailsPending.setVisible(model.appearance == SwapHistoryDetailsModel.Appearance.PENDING)
        binder.swapHistoryDetailsStatus.apply {
            text = model.status
            setTextColorRes(model.appearance.color)
            setDrawableStart(model.appearance.icon, widthInDp = 16, paddingInDp = 4, tint = model.appearance.tint)
        }
        binder.swapHistoryDetailsAmount.text = model.amount.token
        binder.swapHistoryDetailsFiat.setTextOrHide(model.amount.fiat)
        binder.swapHistoryDetailsMessage.setTextOrHide(model.message)
        binder.swapHistoryDetailsAssets.letOrHide(model.assets, binder.swapHistoryDetailsAssets::setModel)
        binder.swapHistoryDetailsTimeline.setProgress(model.completedOperations, model.stages)
        binder.swapHistoryDetailsWarning.setMessageOrHide(model.warning)
        binder.swapHistoryDetailsRate.letOrHide(model.rate) { rate ->
            binder.swapHistoryDetailsRate.showValue(rate.value)
            binder.swapHistoryDetailsRate.setOnClickListener { viewModel.rateClicked(rate) }
        }
        binder.swapHistoryDetailsRoute.setSwapRouteModel(model.route)
        binder.swapHistoryDetailsNetworkFee.letOrHide(model.fee, binder.swapHistoryDetailsNetworkFee::setFeeDisplay)
        binder.swapHistoryDetailsAccounts.showRows(model.accounts)
        binder.swapHistoryDetailsTransactions.showRows(model.transactions)
    }

    private fun TableCellView.applyHistoryTextAppearance() {
        title.setTextAppearance(R.style.TextAppearance_NovaFoundation_Regular_Footnote_Secondary)
        valuePrimary.setTextAppearance(R.style.TextAppearance_NovaFoundation_Regular_Footnote_Primary)
        valueSecondary.setTextAppearance(R.style.TextAppearance_NovaFoundation_Regular_Caption1_Secondary)
    }

    private fun TableView.showRows(rows: List<SwapHistoryDetailsModel.Row>) {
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
                    actionIcon = if (row.action is SwapHistoryDetailsModel.Action.Copy) R.drawable.ic_copy_outline else R.drawable.ic_info,
                    onClick = row.action?.let { action -> { viewModel.rowClicked(action) } },
                )
            }
            addView(cell)
        }
    }
}
