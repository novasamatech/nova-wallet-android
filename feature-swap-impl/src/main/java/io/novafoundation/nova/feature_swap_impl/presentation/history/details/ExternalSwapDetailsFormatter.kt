package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.common.data.network.AppLinksProvider
import io.novafoundation.nova.common.address.AddressIconGenerator
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.utils.ellipsizeMiddle
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.feature_account_api.presenatation.account.icon.createAddressIcon
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution.Status
import io.novafoundation.nova.feature_swap_impl.presentation.common.details.SwapStagesFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Row
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.TokenFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.TokenConfig
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigDecimal
import javax.inject.Inject

internal class ExternalSwapDetailsFormatter @Inject constructor(
    private val tokenFormatter: TokenFormatter,
    private val resourceManager: ResourceManager,
    private val stagesFormatter: SwapStagesFormatter,
    private val addressIconGenerator: AddressIconGenerator,
    private val appLinksProvider: AppLinksProvider,
) {

    suspend fun format(
        execution: ExternalSwapExecution,
        chains: Map<ChainId, Chain>,
        includeExchangeId: Boolean = true,
    ): ExternalSwapDetails {
        val payChain = chains[execution.payAsset.chainId]
        val receiveChain = chains[execution.receiveAsset.chainId]
        val pay = formatAmount(execution.payAmount, execution.payAsset, payChain)
        val refund = execution.refundAmount?.let { formatAmount(it, execution.payAsset, payChain) }
        val rows = buildList {
            if (includeExchangeId) {
                add(Row(title = R.string.swap_external_exchange_id, value = execution.orderId, action = Action.CopyExchangeId(execution.orderId)))
            }
            execution.depositAddress?.let { address ->
                add(
                    Row(
                        title = R.string.swap_history_deposit_address,
                        value = address.ellipsizeMiddle(4),
                        action = addressAction(address, payChain.takeUnless { execution.isSimulated }),
                        icon = payChain?.let { chain ->
                            runCatchingCancellable {
                                addressIconGenerator.createAddressIcon(
                                    chain = chain,
                                    address = address,
                                    sizeInDp = AddressIconGenerator.SIZE_SMALL,
                                    background = AddressIconGenerator.BACKGROUND_TRANSPARENT,
                                )
                            }.getOrNull()
                        },
                    )
                )
            }
            val depositHash = execution.signedHash ?: execution.depositTxHash
            depositHash?.let { hash ->
                add(
                    Row(
                        title = R.string.common_transaction_id,
                        value = hash.ellipsizeMiddle(4),
                        action = transactionAction(hash, payChain, simulated = execution.isSimulated),
                    )
                )
            }
            execution.depositTxHash?.takeIf { it != depositHash }?.let { hash ->
                add(
                    Row(
                        title = R.string.swap_execution_provider_deposit_hash,
                        value = hash.ellipsizeMiddle(4),
                        action = transactionAction(hash, payChain, simulated = execution.isSimulated),
                    )
                )
            }
            if (execution.status == Status.COMPLETED) {
                execution.payoutTxHash?.let { hash ->
                    add(
                        Row(
                            title = R.string.swap_history_payout_transaction,
                            value = hash.ellipsizeMiddle(4),
                            action = transactionAction(hash, receiveChain, simulated = execution.isSimulated),
                        )
                    )
                }
            }
            if (execution.status == Status.REFUNDED) {
                add(
                    Row(
                        title = R.string.swap_history_refund_address,
                        value = execution.refundAddress.ellipsizeMiddle(4),
                        action = addressAction(execution.refundAddress, payChain.takeUnless { execution.isSimulated }),
                    )
                )
                execution.refundTxHash?.let { hash ->
                    add(
                        Row(
                            title = R.string.swap_history_refund_transaction,
                            value = hash.ellipsizeMiddle(4),
                            action = transactionAction(hash, payChain, simulated = execution.isSimulated),
                        )
                    )
                }
            }
        }
        val needsSupport = when (execution.status) {
            ExternalSwapExecution.Status.FAILED, ExternalSwapExecution.Status.ON_HOLD, ExternalSwapExecution.Status.DEPOSIT_BLOCKED -> true
            else -> false
        }
        return ExternalSwapDetails(
            message = message(execution, pay),
            stages = stagesFormatter.format(execution, refund?.toString()),
            warning = warning(execution, pay),
            rows = rows,
            support = if (needsSupport && !execution.isSimulated) {
                SwapHistoryDetailsModel.Support(
                    label = R.string.swap_external_contact_support,
                    url = appLinksProvider.changeNowSupportUrl,
                )
            } else {
                null
            },
        )
    }

    private fun message(order: ExternalSwapExecution, pay: CharSequence): String? = when {
        order.progressStatus == Status.AWAITING_DEPOSIT -> stagesFormatter.depositMessage(order, pay.toString())
        order.isSimulated && order.isFinished -> resourceManager.getString(R.string.swap_simulation_repeat_notice)
        else -> null
    }

    private fun warning(order: ExternalSwapExecution, pay: CharSequence): String? = when (order.progressStatus) {
        Status.DEPOSIT_BLOCKED -> resourceManager.getString(R.string.swap_order_deposit_blocked)
        Status.DEPOSIT_FAILED -> resourceManager.getString(R.string.swap_external_deposit_failed, pay)
        Status.ON_HOLD -> resourceManager.getString(R.string.swap_external_hold_message)
        Status.FAILED -> resourceManager.getString(R.string.swap_external_failed_message)
        Status.EXPIRED -> when {
            order.hasProviderDeposit -> resourceManager.getString(R.string.swap_external_failed_message)
            order.signedHash != null -> resourceManager.getString(R.string.swap_order_deposit_unknown)
            else -> resourceManager.getString(R.string.swap_external_expired_message)
        }
        Status.UNKNOWN -> resourceManager.getString(
            if (order.hasProviderDeposit) R.string.swap_order_deposit_submitted else R.string.swap_order_deposit_unknown
        )
        Status.AWAITING_DEPOSIT, Status.CONFIRMING, Status.EXCHANGING, Status.COMPLETED, Status.REFUNDED -> null
    }

    private fun formatAmount(amount: BigDecimal, asset: FullChainAssetId, chain: Chain?): CharSequence {
        val symbol = chain?.assetsById?.get(asset.assetId)?.symbol
            ?: TokenSymbol(resourceManager.getString(R.string.swap_history_unknown_token))
        return tokenFormatter.formatToken(amount, symbol, TokenConfig(useAbbreviation = false))
    }

    private fun addressAction(address: String, chain: Chain?): Action {
        if (chain == null) return Action.Info(title = R.string.common_address, value = address)

        return Action.External(type = ExternalActions.Type.Address(address), chain = chain)
    }

    private fun transactionAction(hash: String, chain: Chain?, simulated: Boolean): Action {
        if (simulated || chain == null) return Action.Info(title = R.string.common_transaction_id, value = hash)

        return Action.External(type = ExternalActions.Type.Extrinsic(hash), chain = chain)
    }
}
