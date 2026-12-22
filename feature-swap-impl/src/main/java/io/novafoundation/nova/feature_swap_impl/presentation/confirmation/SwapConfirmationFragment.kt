package io.novafoundation.nova.feature_swap_impl.presentation.confirmation

import android.os.Bundle
import android.text.method.LinkMovementMethod
import androidx.core.view.updateLayoutParams
import io.novafoundation.nova.common.utils.clickableSpan
import io.novafoundation.nova.common.utils.colorSpan
import io.novafoundation.nova.common.utils.dp
import io.novafoundation.nova.common.utils.formatting.spannable.SpannableFormatter
import io.novafoundation.nova.common.utils.letOrHide
import io.novafoundation.nova.common.utils.setFullSpan
import io.novafoundation.nova.common.utils.toSpannable
import io.novafoundation.nova.common.view.shape.getRoundedCornerDrawable
import io.novafoundation.nova.feature_account_api.presenatation.chain.loadChainIcon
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
        binder.swapConfirmationAssets.setArrowAppearance(
            background = R.drawable.bg_container_with_border_circle,
            iconTint = R.color.icon_primary,
            iconInsetDp = 4
        )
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
        setupRecipient()
        setupTerms()
    }

    private fun setupRecipient() {
        binder.swapConfirmationRecipientCard.background = requireContext().getRoundedCornerDrawable(
            fillColorRes = R.color.block_background,
            strokeColorRes = R.color.active_border,
            cornerSizeInDp = 16
        )
        binder.swapConfirmationRecipient.image.updateLayoutParams {
            width = 16.dp(requireContext())
            height = 16.dp(requireContext())
        }
    }

    private fun setupTerms() {
        val link = getString(R.string.swap_route_external_terms)
            .toSpannable(clickableSpan(viewModel::termsClicked))
            .setFullSpan(colorSpan(requireContext().getColor(R.color.button_text_accent)))
        val agreement = SpannableFormatter.format(getString(R.string.swap_changenow_terms_agreement), link)

        binder.swapConfirmationTermsLabel.text = agreement
        binder.swapConfirmationTermsLabel.movementMethod = LinkMovementMethod.getInstance()
        binder.swapConfirmationTermsCheckbox.contentDescription = agreement.toString()
        binder.swapConfirmationTermsCheckbox.setOnClickListener {
            viewModel.termsChecked(binder.swapConfirmationTermsCheckbox.isChecked)
        }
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
            binder.swapConfirmationSlippage.showValueOrHide(it.slippage)
            binder.swapConfirmationRoute.setSwapRouteModel(it.swapRouteModel)
            binder.swapConfirmationExecutionTime.showValueOrHide(it.estimatedExecutionTime)
        }

        viewModel.wallet.observe { binder.swapConfirmationWallet.showWallet(it) }
        viewModel.addressFlow.observe { binder.swapConfirmationAccount.showAddress(it) }

        viewModel.showSourceAccount.observe { visible ->
            binder.swapConfirmationWallet.setVisible(visible)
            binder.swapConfirmationAccount.setVisible(visible)
            binder.swapConfirmationSourceAccount.invalidateChildrenVisibility()
        }
        viewModel.recipientCard.observe { card ->
            binder.swapConfirmationRecipientHeader.setVisible(card != null)
            binder.swapConfirmationRecipient.letOrHide(card, ::showRecipient)
            binder.swapConfirmationRecipientCard.invalidateChildrenVisibility()
        }

        viewModel.terms.observe { terms ->
            binder.swapConfirmationTerms.letOrHide(terms) {
                binder.swapConfirmationTermsCheckbox.isChecked = it.checked
                binder.swapConfirmationTermsCheckbox.isEnabled = it.enabled
            }
        }

        viewModel.slippageAlertMixin.slippageAlertMessage.observe { binder.swapConfirmationAlert.setMessageOrHide(it) }

        viewModel.warningMessage.observe { binder.swapConfirmationWarning.setMessageOrHide(it) }

        viewModel.confirmButtonState.observe(binder.swapConfirmationButton::setState)
        viewModel.confirmationMessage.observe { binder.swapConfirmationOrderMessage.setTextOrHide(it) }

        viewModel.showNovaFeeDisclaimer.observe { binder.swapNovaFeeDisclaimer.setVisible(it) }
    }

    private fun showRecipient(card: SwapReviewRecipientModel.Card) {
        binder.swapConfirmationReceiveIcon.loadChainIcon(card.networkIcon, binder.swapConfirmationRecipient.imageLoader)
        binder.swapConfirmationReceiveTitle.text = card.networkTitle

        with(binder.swapConfirmationRecipient) {
            showValue(primary = card.wallet.name, secondary = card.addressLabel)
            valueSecondary.contentDescription = card.address
            image.letOrHide(card.wallet.icon) { setImage(it) }
        }
    }
}
