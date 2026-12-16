package io.novafoundation.nova.feature_swap_impl.data.fees

import io.novafoundation.nova.common.data.network.runtime.binding.bindAccountId
import io.novafoundation.nova.common.data.network.runtime.binding.bindNumber
import io.novafoundation.nova.common.utils.Modules
import io.novafoundation.nova.common.utils.isNonNegative
import io.novafoundation.nova.feature_xcm_api.converter.MultiLocationConverterFactory
import io.novafoundation.nova.feature_xcm_api.multiLocation.bindMultiLocation
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.ext.utilityAsset
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.findEvents
import io.novasama.substrate_sdk_android.runtime.AccountId
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.GenericEvent
import java.math.BigInteger
import javax.inject.Inject

/** Reads a payment event belonging to one extrinsic, in the expected fee currency. */
class SwapSubmissionFeeBinding @Inject constructor(
    private val multiLocationConverterFactory: MultiLocationConverterFactory,
) {

    @Throws(IllegalStateException::class)
    suspend fun paidAmount(chain: Chain, asset: Chain.Asset, signer: AccountId, events: List<GenericEvent.Instance>): BigInteger? {
        if (asset.chainId != chain.id) return null

        val assetPayments = events.findEvents(Modules.ASSET_TX_PAYMENT, "AssetTxFeePaid")
        if (assetPayments.isNotEmpty()) {
            val payment = assetPayments.singleOrNull() ?: return null
            if (payment.arguments.size != 4 || !payment.paidBy(signer)) return null

            val assetId = payment.arguments[3]
            val feeAsset = if (assetId == null) {
                chain.utilityAsset
            } else {
                val multiLocationConverter = multiLocationConverterFactory.defaultSync(chain)
                multiLocationConverter.toChainAsset(bindMultiLocation(assetId)) ?: return null
            }
            if (feeAsset.fullId != asset.fullId) return null

            return payment.actualAmount()
        }

        if (asset.fullId != chain.utilityAsset.fullId) return null
        val payment = events.findEvents(Modules.TRANSACTION_PAYMENT, "TransactionFeePaid").singleOrNull() ?: return null
        if (payment.arguments.size != 3 || !payment.paidBy(signer)) return null

        return payment.actualAmount()
    }

    @Throws(IllegalStateException::class)
    private fun GenericEvent.Instance.paidBy(signer: AccountId): Boolean = bindAccountId(arguments[0]).contentEquals(signer)

    @Throws(IllegalStateException::class)
    private fun GenericEvent.Instance.actualAmount(): BigInteger? {
        // actual_fee already includes the tip. Adding the separately reported tip charges it twice.
        val amount = bindNumber(arguments[1])
        return amount.takeIf { it.isNonNegative }
    }
}
