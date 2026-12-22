package io.novafoundation.nova.feature_swap_impl.presentation.main

import android.os.Bundle
import androidx.core.widget.TextViewCompat
import io.novafoundation.nova.common.utils.setTextColorRes
import coil.ImageLoader
import androidx.core.view.doOnLayout
import androidx.core.view.doOnPreDraw
import io.novafoundation.nova.feature_wallet_api.presentation.view.priceCharts.PriceChartSelectionListener
import kotlinx.coroutines.flow.combine
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.presentation.main.chart.SwapChartHeaderModel
import io.novafoundation.nova.feature_wallet_api.presentation.view.priceCharts.PriceChartModel
import io.novafoundation.nova.common.utils.keyboard.isKeyboardVisible
import io.novafoundation.nova.common.utils.keyboard.setKeyboardVisibilityListener
import io.novafoundation.nova.common.utils.setTextOrHide
import io.novafoundation.nova.feature_wallet_api.presentation.view.priceCharts.PriceChartsView
import android.transition.ChangeBounds
import android.transition.ChangeTransform
import android.transition.Fade
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import io.novafoundation.nova.common.utils.insets.applyStatusBarInsets
import io.novafoundation.nova.common.utils.insets.applySystemBarInsets
import io.novafoundation.nova.common.utils.insets.ImeInsetsState

import io.novafoundation.nova.common.base.BaseFragment
import io.novafoundation.nova.common.di.FeatureUtils
import io.novafoundation.nova.common.mixin.impl.observeValidations
import io.novafoundation.nova.common.utils.hideKeyboard
import io.novafoundation.nova.common.utils.postToUiThread
import io.novafoundation.nova.common.utils.setSelectionEnd
import io.novafoundation.nova.common.utils.setVisible
import io.novafoundation.nova.common.view.showLoadingState
import io.novafoundation.nova.common.view.showValueOrHide
import io.novafoundation.nova.common.view.bottomSheet.description.observeDescription
import io.novafoundation.nova.common.view.ExpandableViewState
import io.novafoundation.nova.common.view.setMessageOrHide
import io.novafoundation.nova.common.view.setProgressState
import io.novafoundation.nova.common.view.setState
import io.novafoundation.nova.common.view.showLoadingValue
import io.novafoundation.nova.feature_swap_api.di.SwapFeatureApi
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.di.SwapFeatureComponent
import io.novafoundation.nova.feature_swap_impl.presentation.main.input.setupSwapAmountInput
import io.novafoundation.nova.feature_swap_impl.databinding.FragmentMainSwapSettingsBinding
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.v2.setupFeeLoading
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.getAsset.bindGetAsset
import javax.inject.Inject

abstract class BaseSwapFormFragment : BaseFragment<SwapMainSettingsViewModel, FragmentMainSwapSettingsBinding>() {

    @Inject
    lateinit var imageLoader: ImageLoader

    protected abstract val display: SwapFormDisplay

    protected open fun initialPayload(): SwapSettingsPayload = SwapSettingsPayload.Restore

    override fun onResume() {
        super.onResume()
        viewModel.setActive(true)
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        binder.root.requestFocus()
    }

    override fun onPause() {
        viewModel.setActive(false)
        super.onPause()
    }

    override fun applyInsets(rootView: View) {
        if (display == SwapFormDisplay.TAB) {
            rootView.applyStatusBarInsets(consume = false)
        } else {
            rootView.applySystemBarInsets(consume = false, imeInsets = ImeInsetsState.ENABLE_IF_SUPPORTED)
        }
    }

    override fun createBinding() = FragmentMainSwapSettingsBinding.inflate(layoutInflater)

    override fun initViews() {
        setupChart()
        setupKeyboard()
        binder.swapMainSettingsContinue.prepareForProgress(this)
        setupHeader()
        binder.swapMainSettingsRetry.setOnClickListener { viewModel.retryQuote() }
        binder.swapMainSettingsSlippage.setOnClickListener { viewModel.openOptions() }
        binder.swapMainSettingsDetailsHeader.setOnClickListener {
            animateDetailsTransition()
            viewModel.toggleDetails()
        }
        binder.swapMainSettingsToolbar.setHomeButtonListener { viewModel.backClicked() }

        binder.swapMainSettingsPayInput.setSelectTokenClickListener {
            finishEditing()
            viewModel.selectPayToken()
        }
        binder.swapMainSettingsReceiveInput.setSelectTokenClickListener {
            finishEditing()
            viewModel.selectReceiveToken()
        }
        binder.swapMainSettingsFlip.setOnClickListener {
            viewModel.flipAssets()
        }
        binder.swapMainSettingsPriceImpact.setOnClickListener { viewModel.priceDifferenceClicked() }
        binder.swapMainSettingsCollapsedRate.setOnClickListener { viewModel.rateDetailsClicked() }
        binder.swapMainSettingsDetailsRate.setOnClickListener { viewModel.rateDetailsClicked() }
        binder.swapMainSettingsDetailsNetworkFee.setOnClickListener { viewModel.networkFeeClicked() }
        binder.swapMainSettingsContinue.setOnClickListener { viewModel.continueButtonClicked() }
        binder.swapMainSettingsRoute.setOnClickListener {
            viewModel.routeClicked()

            hideKeyboard()
        }
    }

    private fun showFormDetails(details: SwapFormDetails) {
        binder.swapMainSettingsDetails.setVisible(details.isVisible)
        binder.swapMainSettingsSlippage.setVisible(details.showOnChainSettings)
        binder.swapMainSettingsMinReceived.setVisible(details.showOnChainSettings)
    }

    private fun setupHeader() {
        val isTab = display == SwapFormDisplay.TAB
        binder.swapMainSettingsToolbar.setVisible(!isTab)
        binder.swapTabTitle.setVisible(isTab)
        binder.swapFormSettings.setOnClickListener { openSettings() }
        binder.swapHistory.setOnClickListener {
            hideKeyboard()
            viewModel.historyClicked()
        }
    }

    private fun openSettings() {
        hideKeyboard()
        viewModel.openOptions()
    }

    private fun setupChart() {
        binder.swapChart.swapChartPlot.apply {
            setPresentation(PriceChartsView.Presentation.PLOT_ONLY)
            setLoadingStyle(PriceChartsView.LoadingStyle.BLOCK)
            setPeriodSpacing(6)
            setPlotHeight(116)
            setAxisVisible(true)
            onPeriodSelected = viewModel.chart::selectPeriod
            selectionListener = PriceChartSelectionListener(viewModel.chart::selectPoint)
        }
        binder.swapChart.swapChartSparkline.apply {
            setPresentation(PriceChartsView.Presentation.SPARKLINE)
            setPlotHeight(20)
        }
        binder.swapChart.swapChartHeader.setOnClickListener { viewModel.chart.toggleExpanded() }
        binder.swapChart.swapChartRetry.setOnClickListener { viewModel.chart.retry() }
    }

    private fun setupKeyboard() {
        val doneListener = TextView.OnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                finishEditing()
                true
            } else {
                false
            }
        }
        binder.swapMainSettingsPayInput.amountInput.setOnEditorActionListener(doneListener)
        binder.swapMainSettingsReceiveInput.amountInput.setOnEditorActionListener(doneListener)

        renderKeyboard(binder.root.isKeyboardVisible())
        viewLifecycleOwner.lifecycle.setKeyboardVisibilityListener(binder.swapMainSettingsScroll, ::renderKeyboard)
    }

    private fun finishEditing() {
        hideKeyboard()
        binder.root.requestFocus()
    }

    private fun renderKeyboard(visible: Boolean) {
        binder.swapContinueContainer.setVisible(!visible)
        binder.swapChart.swapChartHeader.isEnabled = !visible
        viewModel.chart.setKeyboardVisible(visible)
        if (visible) {
            scrollToPayHeader()
        } else {
            binder.swapFormContent.minimumHeight = 0
        }
    }

    private fun scrollToPayHeader() {
        binder.swapMainSettingsScroll.doOnPreDraw { scroll ->
            if (!binder.root.isKeyboardVisible()) return@doOnPreDraw

            val payTop = binder.swapMainSettingsPayHeader.top
            // A short form (e.g. before a quote) still needs enough scroll range to reach You pay.
            binder.swapFormContent.minimumHeight = scroll.height - scroll.paddingBottom - scroll.paddingTop + payTop
            scroll.doOnLayout { it.scrollTo(0, binder.swapMainSettingsPayHeader.top) }
        }
    }

    private fun observeChart(viewModel: SwapMainSettingsViewModel) {
        viewModel.chart.expanded.observe { expanded ->
            val state = if (expanded) ExpandableViewState.EXPANDED else ExpandableViewState.COLLAPSED
            if (binder.swapChart.root.currentState() != state) {
                if (!binder.root.isKeyboardVisible()) animateDetailsTransition()
                binder.swapChart.root.setState(state)
            }
            binder.swapChart.root.setBackgroundResource(if (expanded) R.drawable.bg_block_16 else R.drawable.bg_block_12)
            binder.swapChart.swapChartSparkline.setVisible(!expanded)
        }
        viewModel.chart.plot.observe { plot ->
            binder.swapChart.swapChartPlot.setPlotHeight(if (plot.selectedChart is PriceChartModel.Loading) 64 else 116)
            binder.swapChart.swapChartPlot.setSelectedPeriod(plot.selectedPeriodIndex)
            binder.swapChart.swapChartPlot.setAxisLabelFormatter(viewModel.chart.axisFormatter(plot))
            binder.swapChart.swapChartPlot.setCharts(plot.charts)
            binder.swapChart.swapChartSparkline.setSelectedPeriod(plot.selectedPeriodIndex)
            binder.swapChart.swapChartSparkline.setCharts(plot.charts)
            binder.swapChart.swapChartRetry.setVisible(plot.failed)
        }
        combine(
            viewModel.chart.header,
            viewModel.chart.expanded,
            ::Pair
        ).observe { (header, expanded) -> bindChartHeader(header, expanded) }
    }

    private fun bindChartHeader(header: SwapChartHeaderModel, expanded: Boolean) {
        val priceStyle = if (expanded) {
            R.style.TextAppearance_NovaFoundation_SemiBold_SubHeadline_Primary
        } else {
            R.style.TextAppearance_NovaFoundation_Regular_Footnote_Secondary
        }
        val changeStyle = if (expanded) {
            R.style.TextAppearance_NovaFoundation_Regular_Footnote
        } else {
            R.style.TextAppearance_NovaFoundation_SemiBold_Footnote
        }
        binder.swapChart.swapChartHeader.contentDescription = listOf(header.ticker, header.price, header.change)
            .filter { it.isNotEmpty() }
            .joinToString("  ")
        binder.swapChart.swapChartTitle.text = header.ticker
        binder.swapChart.swapChartPrice.text = header.price
        TextViewCompat.setTextAppearance(binder.swapChart.swapChartPrice, priceStyle)
        binder.swapChart.swapChartChange.text = header.change
        TextViewCompat.setTextAppearance(binder.swapChart.swapChartChange, changeStyle)
        binder.swapChart.swapChartChange.setTextColorRes(header.changeColor)
        binder.swapChart.swapChartPrice.setVisible(header.price.isNotEmpty())
        binder.swapChart.swapChartChange.setVisible(header.change.isNotEmpty())
        binder.swapChart.swapChartDate.text = header.date
        binder.swapChart.swapChartDate.visibility = if (header.date == null) View.INVISIBLE else View.VISIBLE
    }

    private fun animateDetailsTransition() {
        val transition = TransitionSet().apply {
            ordering = TransitionSet.ORDERING_TOGETHER
            duration = 300L
            addTransition(ChangeBounds())
            addTransition(Fade())
            addTransition(ChangeTransform())
        }

        TransitionManager.beginDelayedTransition(binder.swapMainSettingsScroll, transition)
    }

    override fun inject() {
        FeatureUtils.getFeature<SwapFeatureComponent>(
            requireContext(),
            SwapFeatureApi::class.java
        )
            .swapMainSettings()
            .create(this, if (display == SwapFormDisplay.TAB) requireParentFragment() else this, initialPayload(), display)
            .inject(this)
    }

    override fun subscribe(viewModel: SwapMainSettingsViewModel) {
        if (display == SwapFormDisplay.TAB) {
            viewModel.continuationBanner.observeAndResume { model ->
                binder.swapContinuationBanner.setModelOrHide(model, imageLoader, viewModel::continuationClicked)
            }
        }

        viewModel.hasActiveSwap.observe { active ->
            binder.swapHistoryDot.setVisible(active)
            val description = if (active) R.string.swap_history_active_description else R.string.history_v1_9_0
            binder.swapHistory.contentDescription = getString(description)
        }

        observeChart(viewModel)
        observeDescription(viewModel)
        observeValidations(viewModel)
        viewModel.receiveAmountIsApproximate.observe(binder.swapMainSettingsReceiveInput::setApproximate)
        viewModel.amountInputConstraints.observe { limits ->
            binder.swapMainSettingsPayInput.setInputConstraints(limits.pay)
            binder.swapMainSettingsReceiveInput.setInputConstraints(limits.receive)
        }
        setupSwapAmountInput(viewModel.amountInInput, binder.swapMainSettingsPayInput, binder.swapMainSettingsMaxAmount)
        setupSwapAmountInput(viewModel.amountOutInput, binder.swapMainSettingsReceiveInput, maxAvailableView = null)
        viewModel.getAssetOptionsMixin.bindGetAsset(binder.swapMainSettingsGetAssetIn)

        viewModel.feeMixin.setupFeeLoading(binder.swapMainSettingsDetailsNetworkFee)

        viewModel.receiveBalance.observe { binder.swapMainSettingsReceiveBalance.text = it }
        viewModel.quoteProblem.observe(binder.swapMainSettingsAlert::setMessageOrHide)
        viewModel.quoteFailed.observe { binder.swapMainSettingsRetry.setVisible(it) }
        viewModel.priceImpactWarning.observe(binder.swapMainSettingsPriceImpactAlert::setMessageOrHide)
        viewModel.priceImpactDetails.observe(binder.swapMainSettingsPriceImpact::showValueOrHide)
        viewModel.slippageDetails.observe(binder.swapMainSettingsSlippage::showValue)
        viewModel.minimumReceived.observe { binder.swapMainSettingsMinReceived.showValue(it ?: "—") }

        viewModel.rateDetails.observe { binder.swapMainSettingsDetailsRate.showLoadingValue(it) }
        viewModel.swapRouteState.observe(binder.swapMainSettingsRoute::setSwapRouteState)
        viewModel.swapExecutionTime.observe { state ->
            val row = binder.swapMainSettingsExecutionTime
            row.showLoadingState(state) { row.showValueOrHide(it) }
        }
        viewModel.formDetails.observe(::showFormDetails)
        viewModel.detailsExpansion.observe(binder.swapMainSettingsDetails::setState)
        viewModel.collapsedRate.observe(binder.swapMainSettingsCollapsedRate::setTextOrHide)
        viewModel.buttonState.observe(binder.swapMainSettingsContinue::setState)

        viewModel.swapDirectionFlipped.observeEvent {
            postToUiThread {
                val field = when (it) {
                    SwapDirection.SPECIFIED_IN -> binder.swapMainSettingsPayInput
                    SwapDirection.SPECIFIED_OUT -> binder.swapMainSettingsReceiveInput
                }

                field.requestFocus()
                field.amountInput.setSelectionEnd()
            }
        }

        viewModel.validationProgress.observe(binder.swapMainSettingsContinue::setProgressState)
    }
}
