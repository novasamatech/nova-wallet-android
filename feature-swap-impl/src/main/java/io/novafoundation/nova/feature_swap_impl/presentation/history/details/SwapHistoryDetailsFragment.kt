package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.common.base.BaseFragment
import io.novafoundation.nova.common.di.FeatureUtils
import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.domain.dataOrNull
import io.novafoundation.nova.common.domain.isLoading
import io.novafoundation.nova.common.domain.loadedAndEmpty
import io.novafoundation.nova.common.mixin.impl.observeRetries
import io.novafoundation.nova.common.utils.FragmentPayloadCreator
import io.novafoundation.nova.common.utils.PayloadCreator
import io.novafoundation.nova.common.utils.letOrHide
import io.novafoundation.nova.common.utils.payload
import io.novafoundation.nova.common.utils.setTextOrHide
import io.novafoundation.nova.common.utils.setVisible
import io.novafoundation.nova.common.view.TableCellView
import io.novafoundation.nova.common.view.ButtonState
import io.novafoundation.nova.feature_account_api.presenatation.actions.setupExternalActions
import io.novafoundation.nova.feature_swap_api.di.SwapFeatureApi
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.databinding.FragmentSwapHistoryDetailsBinding
import io.novafoundation.nova.feature_swap_impl.di.SwapFeatureComponent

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
        binder.swapHistoryDetailsToolbar.setHomeButtonListener { viewModel.backClicked() }
    }

    override fun subscribe(viewModel: SwapHistoryDetailsViewModel) {
        setupExternalActions(viewModel)
        observeRetries(viewModel)
        viewModel.details.observeAndResume(::showState)
        viewModel.actionInProgress.observe { binder.swapHistoryDetailsAction.setState(if (it) ButtonState.PROGRESS else ButtonState.NORMAL) }
    }

    override fun onResume() {
        super.onResume()
        viewModel.screenResumed()
    }

    private fun showState(state: ExtendedLoadingState<SwapHistoryDetailsModel?>) {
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
        binder.swapHistoryDetailsStatus.text = model.status
        binder.swapHistoryDetailsAmount.setAmount(model.amount)
        binder.swapHistoryDetailsMessage.setTextOrHide(model.message)
        binder.swapHistoryDetailsAssets.letOrHide(model.assets) { assets ->
            binder.swapHistoryDetailsAssets.setAssets(assets.assetIn, assets.assetOut)
        }
        binder.swapHistoryDetailsRows.setVisible(model.rows.isNotEmpty())
        binder.swapHistoryDetailsRows.removeAllViews()
        model.rows.forEach { row ->
            val view = TableCellView.createTableCellView(requireContext()).apply {
                setTitle(row.title)
                showValue(row.value, row.secondary)
                row.action?.let { action ->
                    setPrimaryValueStyle(TableCellView.FieldStyle.LINK)
                    setPrimaryValueEndIcon(R.drawable.ic_copy_outline, R.color.icon_secondary)
                    setOnClickListener { viewModel.rowClicked(action) }
                }
            }
            binder.swapHistoryDetailsRows.addView(view)
        }
    }
}
