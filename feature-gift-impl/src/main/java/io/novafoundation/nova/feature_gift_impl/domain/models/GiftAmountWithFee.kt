package io.novafoundation.nova.feature_gift_impl.domain.models

import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import java.math.BigDecimal

class GiftAmountWithFee(
    amount: BigDecimal,
    val fee: SubmissionFee
) {

    val feeLeavesNoClaimableBalance: Boolean = fee is EvmFee && amount <= BigDecimal.ZERO

    val amount: BigDecimal = if (feeLeavesNoClaimableBalance) BigDecimal.ZERO else amount
}
