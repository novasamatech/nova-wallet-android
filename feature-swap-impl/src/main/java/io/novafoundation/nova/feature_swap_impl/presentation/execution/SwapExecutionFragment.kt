package io.novafoundation.nova.feature_swap_impl.presentation.execution

import android.os.Bundle
import androidx.core.view.updatePadding
import androidx.lifecycle.asLiveData
import io.novafoundation.nova.common.utils.FragmentPayloadCreator
import io.novafoundation.nova.common.utils.PayloadCreator
import io.novafoundation.nova.common.utils.dp
import io.novafoundation.nova.common.utils.payloadOrElse
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Content
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Stage
import io.novafoundation.nova.feature_swap_impl.databinding.ItemSwapExecutionStepBinding
import io.novafoundation.nova.common.utils.setVisible
import io.novafoundation.nova.common.utils.setImageTint
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState
import io.novafoundation.nova.feature_account_api.presenatation.actions.setupExternalActions
import io.novafoundation.nova.common.mixin.impl.observeRetries
import android.view.Gravity
import android.view.animation.AnimationUtils
import android.widget.TextSwitcher
import android.widget.TextView
import io.novafoundation.nova.common.base.BaseFragment
import io.novafoundation.nova.common.di.FeatureUtils
import io.novafoundation.nova.common.utils.makeGone
import io.novafoundation.nova.common.utils.makeVisible
import io.novafoundation.nova.common.utils.setCurrentText
import io.novafoundation.nova.common.utils.setText
import io.novafoundation.nova.common.utils.setTextColorRes
import io.novafoundation.nova.common.view.ExecutionTimerView
import io.novafoundation.nova.common.view.bottomSheet.description.observeDescription
import io.novafoundation.nova.common.view.shape.getBlockDrawable
import io.novafoundation.nova.common.view.shape.getRoundedCornerDrawable
import io.novafoundation.nova.feature_swap_api.di.SwapFeatureApi
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.databinding.FragmentSwapExecutionBinding
import io.novafoundation.nova.feature_swap_impl.di.SwapFeatureComponent
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapProgressModel
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.v2.setupFeeLoading

class SwapExecutionFragment : BaseFragment<SwapExecutionViewModel, FragmentSwapExecutionBinding>() {

    companion object : PayloadCreator<SwapExecutionPayload> by FragmentPayloadCreator() {

        private const val LEGACY_OPERATION = "swap_operation"
        private const val KEY_EXECUTION = "swap_execution_checkpoint"
    }

    private var canClose = false
    private var showingExternalResult = false

    private lateinit var restoredExecution: SwapExecutionSavedState

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restoredExecution = savedInstanceState?.getParcelable(KEY_EXECUTION) ?: SwapExecutionSavedState(
            if (savedInstanceState == null) SwapExecutionSavedState.Status.NEW else SwapExecutionSavedState.Status.RUNNING
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putParcelable(KEY_EXECUTION, viewModel.saveExecutionState())
        super.onSaveInstanceState(outState)
    }

    override fun createBinding() = FragmentSwapExecutionBinding.inflate(layoutInflater)

    override fun initViews() {
        binder.swapExecutionAssets.setArrowBackgroundTint(R.color.swap_pair_arrow_background)
        binder.swapExecutionRate.setOnClickListener { viewModel.rateClicked() }
        binder.swapExecutionNetworkFee.setOnClickListener { viewModel.networkFeeClicked() }
        binder.swapExecutionRoute.setOnClickListener { viewModel.routeClicked() }

        onBackPressed { if (canClose) viewModel.doneClicked() }
        binder.swapExecutionToolbar.setHomeButtonListener { viewModel.doneClicked() }
        binder.swapExecutionSecondaryButton.setOnClickListener { viewModel.doneClicked() }

        binder.swapExecutionTitleSwitcher.applyTitleFactory()
        binder.swapExecutionSubtitleSwitcher.applySubtitleFactory()

        binder.swapExecutionTitleSwitcher.applyAnimators()
        binder.swapExecutionSubtitleSwitcher.applyAnimators()

        binder.swapExecutionToolbar.setHomeButtonVisibility(false)
    }

    override fun inject() {
        FeatureUtils.getFeature<SwapFeatureComponent>(requireContext(), SwapFeatureApi::class.java)
            .swapExecution()
            .create(this, payloadOrElse { SwapExecutionPayload.OnChain(argument(LEGACY_OPERATION)) }, restoredExecution)
            .inject(this)
    }

    override fun subscribe(viewModel: SwapExecutionViewModel) {
        setupExternalActions(viewModel)
        observeDescription(viewModel)

        when (viewModel.payload) {
            is SwapExecutionPayload.OnChain -> subscribeOnChain()
            is SwapExecutionPayload.External -> subscribeExternal()
        }
    }

    private fun subscribeOnChain() {
        binder.swapExecutionDetailsHeader.makeGone()
        observeRetries(viewModel)
        viewModel.swapProgressModel.observe(::setSwapProgress)

        viewModel.feeMixin.setupFeeLoading(binder.swapExecutionNetworkFee)

        viewModel.confirmationDetailsFlow.observe {
            binder.swapExecutionAssets.setModel(it.assets)
            binder.swapExecutionRate.showValue(it.rate)
            binder.swapExecutionRoute.setSwapRouteModel(it.swapRouteModel)
        }
    }

    private fun subscribeExternal() {
        binder.swapExecutionDetails.collapseImmediate()
        binder.swapExecutionDetails.makeGone()
        binder.swapExecutionAssets.makeGone()
        viewModel.externalProgress.asLiveData(timeoutInMs = 0L).observe(viewLifecycleOwner) { model ->
            if (model != null) renderExternal(model) else showMissingOrder()
        }
    }

    private fun renderExternal(model: ExternalSwapExecutionModel) {
        binder.swapExecutionResultInfo.makeVisible()
        binder.swapExecutionDetails.makeVisible()
        binder.swapExecutionAssets.makeVisible()
        binder.swapExecutionAssets.setModel(model.assets)
        binder.swapExecutionRate.showValue(model.executedRate ?: model.rate, model.rate.takeIf { model.executedRate != null })
        binder.swapExecutionRoute.setSwapRouteModel(model.route)
        binder.swapExecutionNetworkFee.showValue(model.fee)
        binder.swapExecutionTime.showValue(model.executionTime.orEmpty())
        binder.swapExecutionRecipient.showValue(model.recipient)
        binder.swapExecutionExchangeId.showValue(model.exchangeId)
        binder.swapExecutionExchangeId.setPrimaryValueEndIcon(R.drawable.ic_copy_outline)
        binder.swapExecutionExchangeId.setOnClickListener { viewModel.copyExchangeId(model.exchangeId) }

        val result = model.content is Content.Result
        if (result != showingExternalResult) binder.swapExecutionDetails.collapseImmediate()
        showingExternalResult = result
        binder.swapExecutionExchangeId.setVisible(result)
        binder.swapExecutionTime.setVisible(!result && model.executionTime != null)
        binder.swapExecutionRecipient.setVisible(!result)
        binder.swapExecutionStepContainer.setVisible(!result)
        binder.swapExecutionSupportId.makeGone()
        binder.swapExecutionResultTransaction.makeGone()
        binder.swapExecutionResultMessage.makeGone()
        binder.swapExecutionSecondaryButton.makeGone()
        binder.swapExecutionScroll.updatePadding(bottom = 84.dp(requireContext()))

        when (val content = model.content) {
            is Content.Running -> renderExternalProgress(content)
            is Content.Result -> renderExternalResult(content, model.exchangeId)
        }
    }

    private fun renderExternalProgress(progress: Content.Running) {
        val sendingDeposit = progress.stage == Stage.DEPOSIT
        canClose = !sendingDeposit
        binder.root.keepScreenOn = sendingDeposit
        binder.swapExecutionToolbar.setHomeButtonVisibility(canClose)
        binder.swapExecutionActionButton.setVisible(canClose)
        binder.swapExecutionActionButton.setText(R.string.common_close)
        binder.swapExecutionActionButton.setOnClickListener { viewModel.doneClicked() }
        val title = when (progress.stage) {
            Stage.DEPOSIT -> R.string.common_do_not_close_app
            Stage.CONFIRMATION, Stage.PAYOUT -> R.string.swap_external_can_close
            Stage.UNKNOWN -> R.string.swap_execution_unknown_title
        }
        binder.swapExecutionTitleSwitcher.setCurrentText(getString(title), colorRes = R.color.text_primary)
        binder.swapExecutionSubtitleSwitcher.makeVisible()
        binder.swapExecutionSubtitleSwitcher.setCurrentText(progress.message, colorRes = R.color.text_secondary)
        binder.swapExecutionResultMessage.setText(R.string.swap_external_continues)
        binder.swapExecutionResultMessage.setVisible(progress.stage == Stage.CONFIRMATION || progress.stage == Stage.PAYOUT)
        binder.swapExecutionStepShimmer.hideShimmer()
        binder.swapExecutionStepContainer.background = requireContext().getBlockDrawable()
        binder.swapExecutionStepLabel.text = progress.progress
        setTimerState(progress.countdown?.let { ExecutionTimerView.State.CountdownTimer(it) })
        showSteps(progress.steps)
    }

    private fun renderExternalResult(result: Content.Result, exchangeId: String) {
        canClose = true
        binder.root.keepScreenOn = false
        binder.swapExecutionToolbar.setHomeButtonVisibility(true)
        binder.swapExecutionSteps.makeGone()
        val success = result.action is Action.ViewToken
        val titleColor = if (success) R.color.text_positive else R.color.text_primary
        setTimerState(if (success) ExecutionTimerView.State.Success else ExecutionTimerView.State.Error)
        binder.swapExecutionTitleSwitcher.setCurrentText(result.title, colorRes = titleColor)
        binder.swapExecutionSubtitleSwitcher.setVisible(result.date != null)
        result.date?.let { binder.swapExecutionSubtitleSwitcher.setCurrentText(it, colorRes = R.color.text_secondary) }
        binder.swapExecutionResultMessage.text = result.message
        binder.swapExecutionResultMessage.setVisible(result.message != null)
        result.transaction?.let { hash ->
            binder.swapExecutionResultTransaction.makeVisible()
            binder.swapExecutionResultTransaction.showValue(hash)
            binder.swapExecutionResultTransaction.setOnClickListener { viewModel.externalTransactionClicked(hash) }
        }

        val action = result.action
        val buttonLabel = when (action) {
            is Action.ViewToken -> {
                binder.swapExecutionSecondaryButton.makeVisible()
                binder.swapExecutionScroll.updatePadding(bottom = 148.dp(requireContext()))
                action.label
            }
            Action.Retry -> getString(R.string.common_try_again)
            Action.ContactSupport -> {
                binder.swapExecutionSupportId.makeVisible()
                binder.swapExecutionSupportId.showValue(exchangeId)
                binder.swapExecutionSupportId.setPrimaryValueEndIcon(R.drawable.ic_copy_outline)
                binder.swapExecutionSupportId.setOnClickListener { viewModel.copyExchangeId(exchangeId) }
                getString(R.string.swap_external_contact_support)
            }
        }
        binder.swapExecutionActionButton.makeVisible()
        binder.swapExecutionActionButton.text = buttonLabel
        binder.swapExecutionActionButton.setOnClickListener { viewModel.externalResultClicked(action) }
    }

    private fun showMissingOrder() {
        canClose = true
        binder.root.keepScreenOn = false
        binder.swapExecutionToolbar.setHomeButtonVisibility(true)
        setTimerState(null)
        binder.swapExecutionTitleSwitcher.setCurrentText(getString(R.string.swap_external_order_unavailable), colorRes = R.color.text_secondary)
        binder.swapExecutionSubtitleSwitcher.makeGone()
        binder.swapExecutionAssets.makeGone()
        binder.swapExecutionStepContainer.makeGone()
        binder.swapExecutionResultInfo.makeGone()
        binder.swapExecutionSteps.makeGone()
        binder.swapExecutionDetails.makeGone()
        binder.swapExecutionSecondaryButton.makeGone()
        binder.swapExecutionActionButton.makeVisible()
        binder.swapExecutionActionButton.setText(R.string.common_close)
        binder.swapExecutionActionButton.setOnClickListener { viewModel.doneClicked() }
    }

    private fun setSwapProgress(model: SwapProgressModel) {
        when (model) {
            is SwapProgressModel.Completed -> setSwapCompleted(model)
            is SwapProgressModel.Failed -> setSwapFailed(model)
            is SwapProgressModel.InProgress -> setSwapInProgress(model)
            is SwapProgressModel.Interrupted -> setSwapInterrupted(model)
        }
    }

    private fun showSteps(steps: List<SwapProgressModel.Step>) {
        binder.swapExecutionSteps.setVisible(steps.isNotEmpty())
        binder.swapExecutionSteps.removeAllViews()
        steps.forEach { step ->
            val item = ItemSwapExecutionStepBinding.inflate(layoutInflater, binder.swapExecutionSteps, true)
            val color = when (step.status) {
                SwapProgressModel.StepStatus.COMPLETED -> R.color.text_positive
                SwapProgressModel.StepStatus.FAILED -> R.color.text_negative
                SwapProgressModel.StepStatus.UNKNOWN -> R.color.text_warning
                SwapProgressModel.StepStatus.PENDING -> R.color.text_secondary
            }
            val icon = when (step.status) {
                SwapProgressModel.StepStatus.COMPLETED -> R.drawable.ic_checkmark
                SwapProgressModel.StepStatus.FAILED -> R.drawable.ic_close_circle
                SwapProgressModel.StepStatus.UNKNOWN -> R.drawable.ic_warning_filled
                SwapProgressModel.StepStatus.PENDING -> R.drawable.ic_time_24
            }
            item.swapStepStatus.setImageResource(icon)
            item.swapStepStatus.setImageTint(requireContext().getColor(color))
            item.swapStepLabel.text = step.label
            item.swapStepLabel.setTextColorRes(color)
            item.swapStepTransaction.setVisible(step.hasTransaction)
            item.swapStepTransaction.setOnClickListener { viewModel.transactionClicked() }
        }
    }

    private fun setSwapInterrupted(model: SwapProgressModel.Interrupted) {
        setTimerState(ExecutionTimerView.State.Error)
        binder.swapExecutionTitleSwitcher.setText(getString(R.string.swap_execution_unknown_title), colorRes = R.color.text_warning)
        binder.swapExecutionSubtitleSwitcher.setText(model.at, colorRes = R.color.text_secondary)
        binder.swapExecutionStepLabel.text = model.reason
        binder.swapExecutionStepShimmer.hideShimmer()
        binder.swapExecutionStepContainer.background = requireContext().getBlockDrawable()
        showSteps(model.steps)
        binder.swapExecutionActionButton.makeVisible()
        binder.swapExecutionActionButton.setText(R.string.common_done)
        binder.swapExecutionActionButton.setOnClickListener { viewModel.doneClicked() }
    }

    private fun setSwapCompleted(model: SwapProgressModel.Completed) {
        setTimerState(ExecutionTimerView.State.Success)

        binder.swapExecutionTitleSwitcher.setText(getString(R.string.common_completed), colorRes = R.color.text_positive)
        binder.swapExecutionSubtitleSwitcher.setText(model.at, colorRes = R.color.text_secondary)

        binder.swapExecutionStepLabel.text = model.operationsLabel
        binder.swapExecutionStepLabel.setTextColorRes(R.color.text_secondary)

        binder.swapExecutionStepShimmer.hideShimmer()
        binder.swapExecutionStepContainer.background = requireContext().getBlockDrawable()

        binder.swapExecutionActionButton.makeVisible()
        binder.swapExecutionActionButton.setText(R.string.common_done)
        binder.swapExecutionActionButton.setOnClickListener { viewModel.doneClicked() }
    }

    private fun setSwapFailed(model: SwapProgressModel.Failed) {
        showSteps(model.steps)
        setTimerState(ExecutionTimerView.State.Error)

        binder.swapExecutionTitleSwitcher.setText(getString(R.string.common_failed), colorRes = R.color.text_negative)
        binder.swapExecutionSubtitleSwitcher.setText(model.at, colorRes = R.color.text_secondary)

        binder.swapExecutionStepLabel.text = model.reason
        binder.swapExecutionStepLabel.setTextColorRes(R.color.text_primary)

        binder.swapExecutionStepShimmer.hideShimmer()
        binder.swapExecutionStepContainer.background = requireContext().getRoundedCornerDrawable(R.color.error_block_background)

        binder.swapExecutionActionButton.makeVisible()
        binder.swapExecutionActionButton.setText(R.string.common_try_again)
        binder.swapExecutionActionButton.setOnClickListener { viewModel.retryClicked() }
    }

    private fun setSwapInProgress(model: SwapProgressModel.InProgress) {
        setTimerState(model.remainingTime?.let { ExecutionTimerView.State.CountdownTimer(it) })

        binder.swapExecutionTitleSwitcher.setCurrentText(getString(R.string.common_do_not_close_app), colorRes = R.color.text_primary)
        binder.swapExecutionSubtitleSwitcher.setCurrentText(model.stepDescription, colorRes = R.color.button_text_accent)

        binder.swapExecutionStepLabel.text = model.operationsLabel
        binder.swapExecutionStepLabel.setTextColorRes(R.color.text_secondary)

        binder.swapExecutionStepShimmer.showShimmer(true)
        binder.swapExecutionStepContainer.background = requireContext().getBlockDrawable()

        binder.swapExecutionActionButton.makeGone()
    }

    private fun setTimerState(state: ExecutionTimerView.State?) {
        binder.swapExecutionTimer.setVisible(state != null)
        if (state == null) binder.swapExecutionTimer.stopTimer() else binder.swapExecutionTimer.setState(state)
    }

    private fun TextSwitcher.applyTitleFactory() {
        setFactory {
            val textView = TextView(context, null, 0, R.style.TextAppearance_NovaFoundation_Bold_Title1)
            textView.setGravity(Gravity.CENTER)
            textView
        }
    }

    private fun TextSwitcher.applySubtitleFactory() {
        setFactory {
            val textView = TextView(context, null, 0, R.style.TextAppearance_NovaFoundation_SemiBold_Body)
            textView.setGravity(Gravity.CENTER)
            textView
        }
    }

    private fun TextSwitcher.applyAnimators() {
        inAnimation = AnimationUtils.loadAnimation(context, R.anim.fade_scale_in)
        outAnimation = AnimationUtils.loadAnimation(context, R.anim.fade_scale_out)
    }
}
