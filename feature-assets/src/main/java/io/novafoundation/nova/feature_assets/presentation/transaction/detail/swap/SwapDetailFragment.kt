package io.novafoundation.nova.feature_assets.presentation.transaction.detail.swap

import io.novafoundation.nova.common.mixin.impl.observeRetries
import io.novafoundation.nova.common.base.BaseFragment
import io.novafoundation.nova.common.di.FeatureUtils
import io.novafoundation.nova.common.domain.dataOrNull
import io.novafoundation.nova.common.domain.isLoading
import io.novafoundation.nova.common.domain.loadedAndEmpty
import io.novafoundation.nova.common.utils.FragmentPayloadCreator
import io.novafoundation.nova.common.utils.PayloadCreator
import io.novafoundation.nova.common.utils.letOrHide
import io.novafoundation.nova.common.utils.setVisible
import io.novafoundation.nova.common.utils.payload
import io.novafoundation.nova.common.view.bottomSheet.description.observeDescription
import io.novafoundation.nova.common.view.showValueOrHide
import io.novafoundation.nova.feature_account_api.view.showWallet
import io.novafoundation.nova.feature_account_api.presenatation.actions.setupExternalActions
import io.novafoundation.nova.feature_account_api.view.showAddress
import io.novafoundation.nova.feature_assets.databinding.FragmentSwapDetailsBinding
import io.novafoundation.nova.feature_assets.di.AssetsFeatureApi
import io.novafoundation.nova.feature_assets.di.AssetsFeatureComponent
import io.novafoundation.nova.feature_assets.presentation.model.showOperationStatus
import io.novafoundation.nova.feature_wallet_api.presentation.view.showLoadingAmount

class SwapDetailFragment : BaseFragment<SwapDetailViewModel, FragmentSwapDetailsBinding>() {

    companion object : PayloadCreator<SwapDetailPayload> by FragmentPayloadCreator()

    override fun createBinding() = FragmentSwapDetailsBinding.inflate(layoutInflater)

    override fun initViews() {
        binder.swapDetailAssets.applySwapArrowStyle()
        binder.swapDetailToolbar.setHomeButtonListener { viewModel.backClicked() }

        binder.swapDetailHash.setOnClickListener {
            viewModel.transactionHashClicked()
        }

        binder.swapDetailAccount.setOnClickListener {
            viewModel.originAddressClicked()
        }

        binder.swapDetailRate.setOnClickListener {
            viewModel.rateClicked()
        }

        binder.swapDetailFee.setOnClickListener {
            viewModel.feeClicked()
        }

        binder.swapDetailsRepeatOperation.setOnClickListener {
            viewModel.repeatOperationClicked()
        }
    }

    override fun inject() {
        val payload = payload<SwapDetailPayload>()

        FeatureUtils.getFeature<AssetsFeatureComponent>(
            requireContext(),
            AssetsFeatureApi::class.java
        )
            .swapDetailComponentFactory()
            .create(this, payload)
            .inject(this)
    }

    override fun subscribe(viewModel: SwapDetailViewModel) {
        setupExternalActions(viewModel)
        observeDescription(viewModel)
        observeRetries(viewModel)

        with(viewModel.operation) {
            binder.swapDetailStatus.showOperationStatus(statusAppearance)
            binder.swapDetailToolbar.setTitle(viewModel.title)

            binder.swapDetailAmount.setTokenAmountTextColor(statusAppearance.amountTint)

            binder.swapDetailHash.showValueOrHide(transactionHash)
        }

        viewModel.amountModel.observe { state ->
            binder.swapDetailAmount.setVisible(state.isLoading || state.dataOrNull != null)
            if (state.isLoading) {
                binder.swapDetailAmount.showLoading()
            } else {
                state.dataOrNull?.let(binder.swapDetailAmount::setAmount)
            }
        }

        viewModel.assets.observe { assets ->
            binder.swapDetailAssets.setVisible(assets.assetIn != null || assets.assetOut != null)
            binder.swapDetailAssets.setAssets(assets.assetIn, assets.assetOut)
        }

        viewModel.rate.observe(binder.swapDetailRate::showValueOrHide)
        viewModel.feeModel.observe { fee ->
            binder.swapDetailFee.setVisible(!fee.loadedAndEmpty())
            binder.swapDetailFee.showLoadingAmount(fee)
        }

        viewModel.walletUi.observe(binder.swapDetailWallet::showWallet)
        viewModel.originAddressModelFlow.observe { address ->
            binder.swapDetailAccount.letOrHide(address, binder.swapDetailAccount::showAddress)
        }
    }
}
