package io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history

import io.novafoundation.nova.common.data.model.DataPage
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation

/**
 * A page of a token's history together with how it was requested from the history source.
 *
 * @param requestedWithPoolRewards whether [operations] came from a request that asked for nomination pool
 * rewards and slashes. Only such a page lists a pool payout as a reward, which makes the transfer of the same
 * payout from the pool's account a duplicate. On any other page that transfer is the only trace of the payout.
 */
class AssetHistoryPage(
    val operations: DataPage<Operation>,
    val requestedWithPoolRewards: Boolean
)
