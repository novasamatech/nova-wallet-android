package io.novafoundation.nova.feature_swap_impl.domain.validation

import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance

sealed class SwapDustCheckFee {

    data object QuoteFee : SwapDustCheckFee()

    data class MaxFeeWithMargin(val amount: Balance) : SwapDustCheckFee()
}
