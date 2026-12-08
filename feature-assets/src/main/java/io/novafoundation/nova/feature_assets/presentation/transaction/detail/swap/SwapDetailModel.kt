package io.novafoundation.nova.feature_assets.presentation.transaction.detail.swap

import androidx.annotation.StringRes
import io.novafoundation.nova.common.address.AddressModel
import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.feature_account_api.presenatation.account.wallet.WalletModel
import io.novafoundation.nova.feature_assets.presentation.model.OperationStatusAppearance
import io.novafoundation.nova.feature_swap_api.presentation.history.SwapHistoryDetailsModel
import io.novafoundation.nova.feature_wallet_api.presentation.model.AmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.view.swap.SwapAssetView

data class SwapDetailModel(
    val title: String,
    val status: String,
    val statusAppearance: OperationStatusAppearance? = null,
    val message: String? = null,
    val amount: AmountModel? = null,
    val assetIn: SwapAssetView.Model? = null,
    val assetOut: SwapAssetView.Model? = null,
    val rate: String? = null,
    val fee: ExtendedLoadingState<AmountModel?>? = null,
    val wallet: WalletModel? = null,
    val address: AddressModel? = null,
    val hash: String? = null,
    val rows: List<SwapHistoryDetailsModel.Row> = emptyList(),
    val button: Button? = null,
) {

    class Button(@StringRes val label: Int, val onClick: () -> Unit)
}
