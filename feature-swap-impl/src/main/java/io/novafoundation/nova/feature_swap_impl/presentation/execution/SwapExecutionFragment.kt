package io.novafoundation.nova.feature_swap_impl.presentation.execution

import android.os.Bundle
import android.view.Gravity
import android.view.animation.AnimationUtils
import android.widget.TextSwitcher
import android.widget.TextView
import io.novafoundation.nova.common.base.BaseFragment
import io.novafoundation.nova.common.di.FeatureUtils
import io.novafoundation.nova.common.mixin.impl.observeRetries
import io.novafoundation.nova.common.mixin.impl.observeValidations
import io.novafoundation.nova.common.utils.FragmentPayloadCreator
import io.novafoundation.nova.common.utils.PayloadCreator
import io.novafoundation.nova.common.utils.letOrHide
import io.novafoundation.nova.common.utils.payload
import io.novafoundation.nova.common.utils.setCurrentText
import io.novafoundation.nova.common.utils.setImageResourceOrHide
import io.novafoundation.nova.common.utils.setImageTint
import io.novafoundation.nova.common.utils.setTextColorRes
import io.novafoundation.nova.common.utils.setTextOrHide
import io.novafoundation.nova.common.utils.setVisible
import io.novafoundation.nova.common.view.ExecutionTimerView
import io.novafoundation.nova.common.view.PrimaryButtonV2
import io.novafoundation.nova.common.view.bottomSheet.description.observeDescription
import io.novafoundation.nova.common.view.setMessageOrHide
import io.novafoundation.nova.common.view.shape.getRoundedCornerDrawable
import io.novafoundation.nova.feature_account_api.presenatation.actions.setupExternalActions
import io.novafoundation.nova.feature_swap_api.di.SwapFeatureApi
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.databinding.FragmentSwapExecutionBinding
import io.novafoundation.nova.feature_swap_impl.databinding.ItemSwapExecutionStepBinding
import io.novafoundation.nova.feature_swap_impl.di.SwapFeatureComponent
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapSession
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.showExchangeId
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.showSwapDetailValue
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.restoreSwapSession
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionButton
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionProgressModel
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionRecipient
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionSavedState
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapProgressModel
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.v2.setupFeeLoading

class SwapExecutionFragment : BaseFragment<SwapExecutionViewModel, FragmentSwapExecutionBinding>() {

    companion object : PayloadCreator<SwapOperationPayload> by FragmentPayloadCreator() {

        private const val KEY_EXECUTION = "swap_execution_checkpoint"
    }

    private lateinit var session: SwapSession

    private lateinit var restoredExecution: SwapExecutionSavedState

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = restoreSwapSession(payload<SwapOperationPayload>().start)
        restoredExecution = savedInstanceState?.getParcelable(KEY_EXECUTION) ?: SwapExecutionSavedState(
            status = if (savedInstanceState == null) SwapExecutionSavedState.Status.NEW else SwapExecutionSavedState.Status.RUNNING
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putParcelable(KEY_EXECUTION, viewModel.saveExecutionState())
        super.onSaveInstanceState(outState)
    }

    override fun createBinding() = FragmentSwapExecutionBinding.inflate(layoutInflater)

    override fun initViews() {
        binder.swapExecutionSimulation.setMessageOrHide(viewModel.simulationMessage)
        binder.swapExecutionAssets.setArrowBackgroundTint(R.color.swap_pair_arrow_background)
        binder.swapExecutionSupportId.setBackgroundResource(R.drawable.bg_swap_timeline_card)
        binder.swapExecutionAttention.background = requireContext().getRoundedCornerDrawable(R.color.warning_block_background, cornerSizeInDp = 36)
        binder.swapExecutionClose.setOnClickListener { viewModel.backClicked() }
        binder.swapExecutionRecipient.setOnClickListener { viewModel.recipientClicked() }
        binder.swapExecutionRate.setOnClickListener { viewModel.rateClicked() }
        binder.swapExecutionNetworkFee.setOnClickListener { viewModel.networkFeeClicked() }
        binder.swapExecutionRoute.setOnClickListener { viewModel.routeClicked() }

        onBackPressed(viewModel::backClicked)
        binder.swapExecutionToolbar.setHomeButtonListener { viewModel.backClicked() }

        binder.swapExecutionTitleSwitcher.applyTitleFactory()
        binder.swapExecutionSubtitleSwitcher.applySubtitleFactory()

        binder.swapExecutionTitleSwitcher.applyAnimators()
        binder.swapExecutionSubtitleSwitcher.applyAnimators()
    }

    override fun inject() {
        FeatureUtils.getFeature<SwapFeatureComponent>(requireContext(), SwapFeatureApi::class.java)
            .swapExecution()
            .create(this, payload(), restoredExecution, session)
            .inject(this)
    }

    override fun subscribe(viewModel: SwapExecutionViewModel) {
        setupExternalActions(viewModel)
        observeDescription(viewModel)
        observeRetries(viewModel)
        observeValidations(viewModel)

        viewModel.feeMixin.setupFeeLoading(
            setFeeStatus = { renderReviewedFee() },
            setUserCanChangeFeeAsset = { editable ->
                binder.swapExecutionNetworkFee.setFeeEditable(editable) { viewModel.feeMixin.changePaymentCurrencyClicked() }
            }
        )
        viewModel.confirmationDetailsFlow.observeAndResume {
            binder.swapExecutionAssets.setModel(it.assets)
            binder.swapExecutionRate.showValue(it.rate)
            binder.swapExecutionRoute.setSwapRouteModel(it.swapRouteModel)
            binder.swapExecutionTime.letOrHide(it.estimatedExecutionTime) { time -> binder.swapExecutionTime.showValue(time) }
            binder.swapExecutionDetailsRows.invalidateChildrenVisibility()
        }
        viewModel.progress.observeAndResume(::render)
    }

    private fun renderReviewedFee() {
        viewModel.reviewedFeeStatus?.let(binder.swapExecutionNetworkFee::setFeeStatus)
    }

    private fun render(model: SwapExecutionProgressModel) {
        binder.root.keepScreenOn = model.keepScreenOn
        binder.swapExecutionToolbar.setHomeButtonVisibility(model.showBack)
        binder.swapExecutionToolbar.titleView.setVisible(!model.showCloseIcon)
        binder.swapExecutionClose.setVisible(model.showCloseIcon)
        binder.swapExecutionResultIcon.setImageResourceOrHide(model.resultIcon)
        binder.swapExecutionAttention.setVisible(model.showAttention)
        binder.swapExecutionTitleSwitcher.setCurrentText(model.title, colorRes = model.titleColor)
        binder.swapExecutionSubtitleSwitcher.setVisible(model.subtitle != null)
        model.subtitle?.let { binder.swapExecutionSubtitleSwitcher.setCurrentText(it, colorRes = model.subtitleColor) }
        setTimerState(model.timer)

        binder.swapExecutionStepContainer.setVisible(model.progress != null)
        binder.swapExecutionStepLabel.text = model.progress
        binder.swapExecutionStepLabel.setTextColorRes(model.progressColor)
        binder.swapExecutionStepContainer.background = if (model.errorBackground) {
            requireContext().getRoundedCornerDrawable(R.color.error_block_background, cornerSizeInDp = 12)
        } else {
            requireContext().getRoundedCornerDrawable(R.color.block_background, R.color.container_border, cornerSizeInDp = 12)
        }
        if (model.shimmer) binder.swapExecutionStepShimmer.showShimmer(true) else binder.swapExecutionStepShimmer.hideShimmer()
        showSteps(model.steps)

        if (model.parts.isEmpty()) {
            binder.swapExecutionTimeline.setProgress(model.completedOperations, model.stages)
        } else {
            binder.swapExecutionTimeline.setParts(model.parts, viewModel::partRouteClicked, viewModel::partRowClicked)
        }
        binder.swapExecutionWarning.setMessageOrHide(model.warning)
        binder.swapExecutionResultMessage.setTextOrHide(model.message)
        showDetails(model)

        showButton(binder.swapExecutionActionButton, model.primaryButton)
        showButton(binder.swapExecutionSecondaryButton, model.secondaryButton)
        binder.swapExecutionActionSpace.setVisible(model.primaryButton != null && model.secondaryButton != null)
        binder.swapExecutionActions.setVisible(model.primaryButton != null || model.secondaryButton != null)
    }

    private fun showDetails(model: SwapExecutionProgressModel) {
        binder.swapExecutionSupportId.showExchangeId(model.supportExchangeId, viewModel::partRowClicked)
        binder.swapExecutionExchangeId.showExchangeId(model.detailsExchangeId, viewModel::partRowClicked)
        binder.swapExecutionResultTransaction.showSwapDetailValue(
            primary = model.transaction.takeIf { model.parts.isEmpty() },
            onClick = model.transaction?.let { hash -> { viewModel.externalTransactionClicked(hash) } },
        )
        binder.swapExecutionProviderTransaction.showSwapDetailValue(
            primary = model.providerTransaction.takeIf { model.parts.isEmpty() },
            onClick = model.providerTransaction?.let { hash -> { viewModel.externalTransactionClicked(hash) } },
        )
        binder.swapExecutionAssets.setVisible(model.showReviewedTerms || model.assets != null)
        model.assets?.let(binder.swapExecutionAssets::setModel)
        binder.swapExecutionDetails.setVisible(model.showOperationDetails)
        if (!model.showReviewedTerms) binder.swapExecutionTime.setVisible(model.details?.executionTime != null)
        binder.swapExecutionRecipient.letOrHide(model.details?.recipient, ::showRecipient)
        binder.swapExecutionRate.setVisible(model.showReviewedTerms || model.details?.rate != null)
        renderReviewedFee()
        model.details?.let { details ->
            details.rate?.let { binder.swapExecutionRate.showValue(it) }
            binder.swapExecutionRoute.setSwapRouteModel(details.route)
            binder.swapExecutionNetworkFee.setFeeDisplay(details.fee)
            details.executionTime?.let(binder.swapExecutionTime::showValue)
        }
        binder.swapExecutionRoute.setVisible(model.parts.isEmpty())
        binder.swapExecutionDetailsRows.invalidateChildrenVisibility()
    }

    private fun showRecipient(recipient: SwapExecutionRecipient) {
        with(binder.swapExecutionRecipient) {
            showValue(primary = recipient.primary, secondary = recipient.secondary)
            valueSecondary.contentDescription = recipient.address
            image.letOrHide(recipient.icon) { setImage(it) }
        }
    }

    private fun showButton(view: PrimaryButtonV2, button: SwapExecutionButton?) {
        view.setVisible(button != null)
        button?.let { model ->
            view.text = model.label
            view.setOnClickListener { viewModel.actionClicked(model.action) }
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
