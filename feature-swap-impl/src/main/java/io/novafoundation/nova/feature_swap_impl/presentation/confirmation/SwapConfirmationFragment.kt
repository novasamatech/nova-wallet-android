package io.novafoundation.nova.feature_swap_impl.presentation.confirmation

import android.content.Context
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import io.novafoundation.nova.common.utils.FragmentPayloadCreator
import io.novafoundation.nova.common.utils.PayloadCreator
import io.novafoundation.nova.common.utils.payload
import io.novafoundation.nova.common.mixin.impl.observeRetries
import io.novafoundation.nova.common.base.BaseFragment
import io.novafoundation.nova.common.di.FeatureUtils
import io.novafoundation.nova.common.mixin.impl.observeValidations
import io.novafoundation.nova.common.view.bottomSheet.description.observeDescription
import io.novafoundation.nova.common.utils.setVisible
import io.novafoundation.nova.common.utils.setTextOrHide
import io.novafoundation.nova.common.view.showValueOrHide
import io.novafoundation.nova.common.view.setMessageOrHide
import io.novafoundation.nova.feature_account_api.view.showWallet
import io.novafoundation.nova.feature_account_api.presenatation.actions.setupExternalActions
import io.novafoundation.nova.feature_account_api.view.showAddress
import io.novafoundation.nova.feature_swap_api.di.SwapFeatureApi
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.databinding.FragmentSwapConfirmationBinding
import io.novafoundation.nova.feature_swap_impl.di.SwapFeatureComponent
import io.novafoundation.nova.feature_swap_impl.domain.swap.OrderAttemptId
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.v2.setupFeeLoading

private const val SAVED_REVIEW = "confirmed_review"
private const val LEGACY_OPERATION = "swap_operation"
private const val LEGACY_ORDER_ATTEMPT = "swap_order_attempt"

class SwapConfirmationFragment : BaseFragment<SwapConfirmationViewModel, FragmentSwapConfirmationBinding>() {

    companion object : PayloadCreator<SwapConfirmationPayload> by FragmentPayloadCreator()

    override fun onAttach(context: Context) {
        super.onAttach(context)

        val arguments = requireArguments()
        if (!arguments.containsKey(LEGACY_OPERATION)) return

        // Retain the order attempt when Android restores a Review opened by an older build.
        val restored = SwapConfirmationPayload(
            operation = argument(LEGACY_OPERATION),
            orderAttemptId = arguments.getString(LEGACY_ORDER_ATTEMPT) ?: OrderAttemptId.create().value,
        )
        arguments.putAll(createPayload(restored))
        arguments.remove(LEGACY_OPERATION)
        arguments.remove(LEGACY_ORDER_ATTEMPT)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getParcelable<SwapConfirmationPayload>(SAVED_REVIEW)?.let { review ->
            requireArguments().putAll(createPayload(review))
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        viewModel.confirmedExternalReview?.let { outState.putParcelable(SAVED_REVIEW, it) }
    }

    override fun createBinding() = FragmentSwapConfirmationBinding.inflate(layoutInflater)

    override fun initViews() {
        binder.swapConfirmationAssets.setArrowBackgroundTint(R.color.swap_pair_arrow_background)
        binder.swapConfirmationToolbar.setHomeButtonListener { viewModel.backClicked() }
        binder.swapConfirmationButton.prepareForProgress(this)

        binder.swapConfirmationRate.setOnClickListener { viewModel.rateClicked() }
        binder.swapConfirmationSlippage.setOnClickListener { viewModel.slippageClicked() }
        binder.swapConfirmationNetworkFee.setOnClickListener { viewModel.networkFeeClicked() }
        binder.swapConfirmationAccount.setOnClickListener { viewModel.accountClicked() }
        binder.swapConfirmationButton.setOnClickListener { viewModel.confirmButtonClicked() }
        binder.swapConfirmationRoute.setOnClickListener { viewModel.routeClicked() }

        binder.swapNovaFeeDisclaimer.text = viewModel.novaFeeDisclaimerText
    }

    override fun inject() {
        FeatureUtils.getFeature<SwapFeatureComponent>(
            requireContext(),
            SwapFeatureApi::class.java
        )
            .swapConfirmation()
            .create(this, payload())
            .inject(this)
    }

    override fun subscribe(viewModel: SwapConfirmationViewModel) {
        observeRetries(viewModel)

        observeValidations(viewModel)
        setupExternalActions(viewModel)
        observeDescription(viewModel)

        viewModel.feeMixin.setupFeeLoading(binder.swapConfirmationNetworkFee)

        viewModel.swapDetails.observe {
            binder.swapConfirmationAssets.setModel(it.assets)
            binder.swapConfirmationRate.showValue(it.rate)
            binder.swapConfirmationSlippage.showValue(it.slippage)
            binder.swapConfirmationRoute.setSwapRouteModel(it.swapRouteModel)
            binder.swapConfirmationExecutionTime.showValueOrHide(it.estimatedExecutionTime)
        }

        viewModel.wallet.observe { binder.swapConfirmationWallet.showWallet(it) }
        viewModel.addressFlow.observe { binder.swapConfirmationAccount.showAddress(it) }

        viewModel.recipient.observe { recipient ->
            when (recipient) {
                SwapReviewRecipientModel.Hidden -> binder.swapConfirmationRecipientAddress.setVisible(false)
                is SwapReviewRecipientModel.Available -> showRecipient(recipient.networkName, recipient.address)
                is SwapReviewRecipientModel.MissingAccount -> {
                    val message = getString(R.string.account_chain_not_found, recipient.networkName)
                    showRecipient(recipient.networkName, message)
                }
            }
            binder.swapConfirmationRecipientCard.invalidateChildrenVisibility()
        }

        viewModel.slippageAlertMixin.slippageAlertMessage.observe { binder.swapConfirmationAlert.setMessageOrHide(it) }

        viewLifecycleOwner.lifecycleScope.launchWhenResumed {
            viewModel.canOpenExternalExecution.first { it }
            viewModel.openExternalExecution()
        }
        viewModel.confirmButtonState.observe(binder.swapConfirmationButton::setState)
        viewModel.orderMessage.observe { binder.swapConfirmationOrderMessage.setTextOrHide(it) }

        viewModel.showTermsEvent.observeEvent { SwapTermsBottomSheet.show(childFragmentManager) }

        viewModel.showNovaFeeDisclaimer.observe { binder.swapNovaFeeDisclaimer.setVisible(it) }
    }

    private fun showRecipient(networkName: String, text: String) {
        binder.swapConfirmationRecipientCard.setTitle(getString(R.string.swap_receive_on_network, networkName))
        binder.swapConfirmationRecipientAddress.text = text
        binder.swapConfirmationRecipientAddress.setVisible(true)
    }
}
