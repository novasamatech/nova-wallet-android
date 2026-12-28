package io.novafoundation.nova.feature_gift_impl.domain.models

import io.novafoundation.nova.feature_gift_impl.domain.models.Gift.Status.CLAIMED
import io.novafoundation.nova.feature_gift_impl.domain.models.Gift.Status.RECLAIMED
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.balances.model.ChainAssetBalance
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainAssetId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novasama.substrate_sdk_android.hash.isPositive
import java.math.BigInteger
import java.util.Date

class Gift(
    val id: Long,
    val amount: BigInteger,
    val creatorMetaId: Long,
    val chainId: ChainId,
    val assetId: ChainAssetId,
    val status: Status,
    val giftAccountId: ByteArray,
    val creationDate: Date,
    val expectedFundingAmount: BigInteger = amount
) {
    enum class Status {
        PENDING,
        CLAIMED,
        RECLAIMED,
        AWAITING_FUNDING
    }
}

fun Gift.Status.isClaimed() = this == CLAIMED || this == RECLAIMED

internal fun ChainAssetBalance.coversGiftFunding(expectedFundingAmount: BigInteger): Boolean {
    return expectedFundingAmount.isPositive() && transferable >= expectedFundingAmount
}
