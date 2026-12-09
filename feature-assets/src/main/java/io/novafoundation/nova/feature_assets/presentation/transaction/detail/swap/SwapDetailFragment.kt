package io.novafoundation.nova.feature_assets.presentation.transaction.detail.swap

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
import io.novafoundation.nova.common.view.TableCellView
import io.novafoundation.nova.common.view.bottomSheet.description.observeDescription
import io.novafoundation.nova.common.view.showValueOrHide
import io.novafoundation.nova.feature_account_api.presenatation.actions.setupExternalActions
import io.novafoundation.nova.feature_account_api.view.showAddress
import io.novafoundation.nova.feature_account_api.view.showWallet
import io.novafoundation.nova.feature_assets.R
import io.novafoundation.nova.feature_assets.databinding.FragmentSwapDetailsBinding
import io.novafoundation.nova.feature_assets.di.AssetsFeatureApi
import io.novafoundation.nova.feature_assets.di.AssetsFeatureComponent
import io.novafoundation.nova.feature_swap_api.presentation.history.SwapHistoryDetailsModel
import io.novafoundation.nova.feature_wallet_api.presentation.view.showLoadingAmount

class SwapDetailFragment : BaseFragment<SwapDetailViewModel, FragmentSwapDetailsBinding>() {

    companion object : PayloadCreator<SwapDetailPayload> by FragmentPayloadCreator()

    override fun createBinding() = FragmentSwapDetailsBinding.inflate(layoutInflater)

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

    override fun initViews() {
        binder.swapDetailToolbar.setHomeButtonListener { viewModel.backClicked() }

        binder.swapDetailHash.setOnClickListener { viewModel.transactionHashClicked() }
        binder.swapDetailAccount.setOnClickListener { viewModel.originAddressClicked() }
        binder.swapDetailRate.setOnClickListener { viewModel.rateClicked() }
        binder.swapDetailFee.setOnClickListener { viewModel.feeClicked() }
    }

    override fun subscribe(viewModel: SwapDetailViewModel) {
        setupExternalActions(viewModel)
        observeDescription(viewModel)
        observeRetries(viewModel)

        viewModel.details.observeAndResume(::showState)
    }

    private fun showState(state: ExtendedLoadingState<SwapDetailModel?>) {
        binder.swapDetailLoading.setVisible(state.isLoading)
        binder.swapDetailMissing.setVisible(state.loadedAndEmpty())
        binder.scrollView2.setVisible(state.dataOrNull != null)
        binder.swapDetailButton.letOrHide(state.dataOrNull?.button) { button ->
            binder.swapDetailButton.setText(button.label)
            binder.swapDetailButton.setOnClickListener { button.onClick() }
        }
        state.dataOrNull?.let(::showDetails)
    }

    private fun showDetails(model: SwapDetailModel) {
        binder.swapDetailToolbar.setTitle(model.title)
        val appearance = model.statusAppearance
        binder.swapDetailStatus.text = model.status
        binder.swapDetailStatus.setTextColorRes(appearance?.statusTextTint ?: R.color.text_secondary)
        binder.swapDetailStatus.setDrawableStart(appearance?.icon, widthInDp = 16, paddingInDp = 4, tint = appearance?.statusIconTint)
        binder.swapDetailAmount.setTokenAmountTextColor(appearance?.amountTint ?: R.color.text_primary)
        binder.swapDetailAmount.letOrHide(model.amount, binder.swapDetailAmount::setAmount)
        binder.swapDetailMessage.setTextOrHide(model.message)
        binder.swapDetailAssets.setVisible(model.assetIn != null || model.assetOut != null)
        binder.swapDetailAssets.setAssets(model.assetIn, model.assetOut)
        binder.swapDetailRateSection.setVisible(model.rate != null || model.fee != null)
        binder.swapDetailRate.letOrHide(model.rate, binder.swapDetailRate::showValue)
        binder.swapDetailFee.letOrHide(model.fee, binder.swapDetailFee::showLoadingAmount)
        binder.swapDetailWalletSection.setVisible(model.wallet != null || model.address != null)
        binder.swapDetailWallet.letOrHide(model.wallet, binder.swapDetailWallet::showWallet)
        binder.swapDetailAccount.letOrHide(model.address, binder.swapDetailAccount::showAddress)
        binder.swapDetailTxSection.setVisible(model.hash != null)
        binder.swapDetailHash.showValueOrHide(model.hash)
        showRows(model.rows)
    }

    private fun showRows(rows: List<SwapHistoryDetailsModel.Row>) {
        binder.swapDetailRows.setVisible(rows.isNotEmpty())
        binder.swapDetailRows.removeAllViews()
        rows.forEach { row ->
            val view = TableCellView.createTableCellView(requireContext()).apply {
                setTitle(row.title)
                showValue(row.value, row.secondary)
                row.action?.let { action ->
                    setPrimaryValueStyle(TableCellView.FieldStyle.LINK)
                    setPrimaryValueEndIcon(R.drawable.ic_copy_outline, R.color.icon_secondary)
                    setOnClickListener { viewModel.rowClicked(action) }
                }
            }
            binder.swapDetailRows.addView(view)
        }
    }
}
