package io.novafoundation.nova.feature_swap_impl.presentation.confirmation

import android.os.Bundle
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
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapSession
import io.novafoundation.nova.feature_swap_impl.presentation.common.state.restoreSwapSession
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.databinding.FragmentSwapConfirmationBinding
import io.novafoundation.nova.feature_swap_impl.di.SwapFeatureComponent
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.v2.setupFeeLoading

class SwapConfirmationFragment : BaseFragment<SwapConfirmationViewModel, FragmentSwapConfirmationBinding>() {

    companion object : PayloadCreator<SwapOperationPayload> by FragmentPayloadCreator()

    private lateinit var session: SwapSession

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = restoreSwapSession(payload<SwapOperationPayload>().start)
    }

    override fun createBinding() = FragmentSwapConfirmationBinding.inflate(layoutInflater)

    override fun initViews() {
        binder.swapConfirmationAssets.setArrowBackgroundTint(R.color.swap_pair_arrow_background)
        onBackPressed(viewModel::backClicked)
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
            .create(this, payload(), session)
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

        viewModel.simulationMessage.observe { binder.swapConfirmationSimulation.setMessageOrHide(it) }

        viewModel.confirmButtonState.observe(binder.swapConfirmationButton::setState)
        viewModel.confirmationMessage.observe { binder.swapConfirmationOrderMessage.setTextOrHide(it) }

        viewModel.showTermsEvent.observeEvent { SwapTermsBottomSheet.show(childFragmentManager) }

        viewModel.showNovaFeeDisclaimer.observe { binder.swapNovaFeeDisclaimer.setVisible(it) }
    }

    private fun showRecipient(networkName: String, text: String) {
        binder.swapConfirmationRecipientCard.setTitle(getString(R.string.swap_receive_on_network, networkName))
        binder.swapConfirmationRecipientAddress.text = text
        binder.swapConfirmationRecipientAddress.setVisible(true)
    }
}
