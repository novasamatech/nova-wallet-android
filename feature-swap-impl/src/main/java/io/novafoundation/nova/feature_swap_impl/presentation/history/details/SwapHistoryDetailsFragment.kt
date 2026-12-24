package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import androidx.core.view.isVisible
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
import io.novafoundation.nova.common.utils.setDrawableStart
import io.novafoundation.nova.common.utils.setTextColorRes
import io.novafoundation.nova.common.utils.setTextOrHide
import io.novafoundation.nova.common.utils.setVisible
import io.novafoundation.nova.common.view.bottomSheet.description.observeDescription
import io.novafoundation.nova.common.view.setMessageOrHide
import io.novafoundation.nova.feature_account_api.presenatation.actions.setupExternalActions
import io.novafoundation.nova.feature_swap_api.di.SwapFeatureApi
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.databinding.FragmentSwapHistoryDetailsBinding
import io.novafoundation.nova.feature_swap_impl.di.SwapFeatureComponent
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.applyHistoryTextAppearance
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.showExchangeId
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.showRows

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
        val cards = listOf(binder.swapHistoryDetailsSummary, binder.swapHistoryDetailsAccounts)
        cards.forEach { card ->
            card.dividersVisible = false
            card.setBackgroundResource(R.drawable.bg_swap_timeline_card)
        }
        binder.swapRemainingFee.applyHistoryTextAppearance()
        binder.swapRemainingRoute.setOnClickListener { viewModel.remainingRouteClicked() }
        binder.swapRemainingFee.setOnClickListener { viewModel.remainingFeeClicked() }
        binder.swapHistoryDetailsAction.prepareForProgress(viewLifecycleOwner)
        binder.swapRemainingContinue.prepareForProgress(viewLifecycleOwner)
        binder.swapRemainingContinue.setText(R.string.common_continue)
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
        viewModel.actionInProgress.observeAndResume(::showActionProgress)
    }

    override fun onResume() {
        super.onResume()
        viewModel.screenResumed()
    }

    private fun showState(state: ExtendedLoadingState<SwapHistoryDetailsModel?>) {
        val model = state.dataOrNull
        val title = if (model?.continuation != null) getString(R.string.operations_swap_title) else model?.date
        binder.swapHistoryDetailsToolbar.setTitle(title)
        binder.swapHistoryDetailsLoading.setVisible(state.isLoading)
        binder.swapHistoryDetailsMissing.setVisible(state.loadedAndEmpty())
        binder.swapHistoryDetailsContent.setVisible(state.dataOrNull != null)
        binder.swapHistoryDetailsSupport.letOrHide(state.dataOrNull?.support) { support ->
            binder.swapHistoryDetailsSupport.setText(support.label)
            binder.swapHistoryDetailsSupport.setOnClickListener { viewModel.supportClicked(support) }
        }
        val footerButton = model?.button?.takeIf { model.continuation == null }
        binder.swapHistoryDetailsActions.setVisible(model?.support != null || footerButton != null)
        binder.swapHistoryDetailsAction.letOrHide(footerButton) { button ->
            binder.swapHistoryDetailsAction.setText(button.label)
            binder.swapHistoryDetailsAction.setOnClickListener { viewModel.actionClicked(button) }
        }
        state.dataOrNull?.let(::showDetails)
        showActionProgress(viewModel.actionInProgress.value)
    }

    private fun showActionProgress(loading: Boolean) {
        binder.swapHistoryDetailsAction.showProgress(loading && binder.swapHistoryDetailsAction.isVisible)
        binder.swapRemainingContinue.showProgress(loading && binder.swapRemainingCard.isVisible)
    }

    private fun showDetails(model: SwapHistoryDetailsModel) {
        val progress = model.continuation?.progress
        val partial = progress != null
        binder.swapPartSuccess.setVisible(partial)
        binder.swapPartDone.setTextOrHide(progress)
        binder.swapHistoryDetailsTransferDirection.setVisible(!partial)
        binder.swapHistoryDetailsAmount.setVisible(!partial)
        binder.swapHistoryStatusContainer.setVisible(!partial)
        binder.swapHistoryDetailsPending.setVisible(model.appearance == SwapHistoryDetailsModel.Appearance.PENDING)
        binder.swapHistoryDetailsStatus.apply {
            text = model.status
            setTextColorRes(model.appearance.color)
            setDrawableStart(model.appearance.icon, widthInDp = 16, paddingInDp = 4, tint = model.appearance.tint)
        }
        binder.swapHistoryDetailsAmount.text = model.amount.token
        binder.swapHistoryDetailsFiat.setTextOrHide(model.amount.fiat.takeUnless { partial })
        binder.swapHistoryDetailsMessage.setTextOrHide(model.message)
        binder.swapHistoryDetailsAssets.letOrHide(model.assets, binder.swapHistoryDetailsAssets::setModel)
        binder.swapHistoryDetailsTimeline.setParts(model.parts, viewModel::partRouteClicked, viewModel::rowClicked)
        showContinuation(model)
        binder.swapHistoryDetailsWarning.setMessageOrHide(model.warning)
        binder.swapHistoryDetailsRate.letOrHide(model.rate) { rate ->
            binder.swapHistoryDetailsRate.showValue(rate.value)
            binder.swapHistoryDetailsRate.setOnClickListener { viewModel.rateClicked(rate) }
        }
        binder.swapHistoryDetailsRoute.setSwapRouteModel(model.route)
        binder.swapHistoryDetailsNetworkFee.letOrHide(model.fee, binder.swapHistoryDetailsNetworkFee::setFeeDisplay)
        binder.swapHistoryDetailsAccounts.showRows(model.accounts, viewModel::rowClicked)
    }

    private fun showContinuation(model: SwapHistoryDetailsModel) {
        val card = model.continuation
        binder.swapRemainingCard.letOrHide(card) {
            binder.swapRemainingTitle.text = it.title
            binder.swapRemainingSubtitle.text = it.subtitle
            binder.swapRemainingRoute.setSwapRouteModel(it.route)
            binder.swapRemainingExchangeId.showExchangeId(it.exchangeId, viewModel::rowClicked)
            binder.swapRemainingFee.letOrHide(it.fee, binder.swapRemainingFee::setFeeDisplay)
            binder.swapRemainingContinue.setOnClickListener { model.button?.let(viewModel::actionClicked) }
        }
    }
}
