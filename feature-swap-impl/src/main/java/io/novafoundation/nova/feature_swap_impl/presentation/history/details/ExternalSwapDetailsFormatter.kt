package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA.ExchangerAAssetExchange
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryReceive
import io.novafoundation.nova.feature_swap_impl.domain.history.historyReceive
import io.novafoundation.nova.feature_swap_impl.domain.swap.toHistoryStatus
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFormatter
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_swap_impl.presentation.execution.ExternalSwapExecutionFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.ExternalSwapExecutionModel.Content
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
    private val executionFormatter: ExternalSwapExecutionFormatter,
    private val historyFormatter: SwapHistoryFormatter,
) {

    fun format(execution: ExternalSwapExecution, chains: Map<ChainId, Chain>): ExternalSwapDetails {
        val payChain = chains[execution.payAsset.chainId]
        val receiveChain = chains[execution.receiveAsset.chainId]
        val pay = formatAmount(execution.payAmount, execution.payAsset, payChain)
        val refund = execution.refundAmount?.let { formatAmount(it, execution.payAsset, payChain) }
        val receiveSymbol = receiveChain?.assetsById?.get(execution.receiveAsset.assetId)?.symbol?.value
            ?: resourceManager.getString(R.string.swap_history_unknown_token)
        val content = executionFormatter.formatContent(execution, pay.toString(), receiveSymbol, refund?.toString(), null, null)
        val message = when (content) {
            is Content.Running -> "${content.progress}\n${content.message}"
            is Content.Result -> content.message
        }
        val rows = buildList {
            add(Row(title = R.string.swap_field_asset_from_title, value = pay, secondary = payChain?.name ?: execution.payAsset.chainId))
            execution.actualPayAmount?.let {
                add(
                    Row(
                        title = R.string.swap_history_paid,
                        value = formatAmount(it, execution.payAsset, payChain),
                        secondary = payChain?.name ?: execution.payAsset.chainId,
                    )
                )
            }
            add(receiveRow(execution, receiveChain))
            val route = listOf(
                payChain?.name ?: execution.payAsset.chainId,
                ExchangerAAssetExchange.DISPLAY_NAME,
                receiveChain?.name ?: execution.receiveAsset.chainId,
            ).joinToString(" → ")
            add(Row(title = R.string.swap_route, value = route))
            refund?.let { add(Row(title = R.string.swap_history_refund, value = it, secondary = payChain?.name ?: execution.payAsset.chainId)) }
            execution.updatedAt?.let { add(Row(title = R.string.swap_history_last_updated, value = resourceManager.formatDateTime(it.time))) }
            add(Row(title = R.string.swap_external_exchange_id, value = execution.orderId, action = Action.Copy(execution.orderId)))
            execution.depositAddress?.let {
                add(
                    Row(
                        title = R.string.swap_history_deposit_address,
                        value = it,
                        secondary = payChain?.name ?: execution.payAsset.chainId,
                        action = if (execution.isSimulated) Action.Copy(it) else addressAction(it, payChain),
                    )
                )
            }
            add(
                Row(
                    title = R.string.wallet_recipient,
                    value = execution.payoutAddress,
                    secondary = receiveChain?.name ?: execution.receiveAsset.chainId,
                    action = addressAction(execution.payoutAddress, receiveChain),
                )
            )
            add(
                Row(
                    title = R.string.swap_history_refund_address,
                    value = execution.refundAddress,
                    secondary = payChain?.name ?: execution.payAsset.chainId,
                    action = addressAction(execution.refundAddress, payChain),
                )
            )
            val depositHash = execution.signedHash ?: execution.depositTxHash
            depositHash?.let {
                add(
                    Row(
                        title = R.string.swap_history_deposit_transaction,
                        value = it,
                        secondary = payChain?.name ?: execution.payAsset.chainId,
                        action = transactionAction(it, payChain, simulated = execution.isSimulated),
                    )
                )
            }
            execution.depositTxHash?.takeIf { it != depositHash }?.let {
                add(
                    Row(
                        title = R.string.swap_history_provider_deposit_transaction,
                        value = it,
                        secondary = payChain?.name ?: execution.payAsset.chainId,
                        action = transactionAction(it, payChain, simulated = execution.isSimulated),
                    )
                )
            }
            execution.payoutTxHash?.let {
                add(
                    Row(
                        title = R.string.swap_history_payout_transaction,
                        value = it,
                        secondary = receiveChain?.name ?: execution.receiveAsset.chainId,
                        action = transactionAction(it, receiveChain, simulated = execution.isSimulated),
                    )
                )
            }
            execution.refundTxHash?.let {
                add(
                    Row(
                        title = R.string.swap_history_refund_transaction,
                        value = it,
                        secondary = payChain?.name ?: execution.payAsset.chainId,
                        action = transactionAction(it, payChain, simulated = execution.isSimulated),
                    )
                )
            }
        }
        val needsSupport = when (execution.status) {
            ExternalSwapExecution.Status.FAILED, ExternalSwapExecution.Status.ON_HOLD, ExternalSwapExecution.Status.DEPOSIT_BLOCKED -> true
            else -> false
        }
        return ExternalSwapDetails(
            status = historyFormatter.status(execution.toHistoryStatus(), simulated = execution.isSimulated),
            message = message,
            rows = rows,
            support = if (needsSupport && !execution.isSimulated) {
                SwapHistoryDetailsModel.Support(
                    label = R.string.swap_external_contact_support,
                    url = "https://support.changenow.io/hc/en-us/requests/new",
                )
            } else {
                null
            },
        )
    }

    private fun receiveRow(execution: ExternalSwapExecution, chain: Chain?): Row {
        val network = chain?.name ?: execution.receiveAsset.chainId
        return when (val receive = execution.historyReceive()) {
            is SwapHistoryReceive.Received -> Row(
                title = R.string.swap_history_received,
                value = formatAmount(receive.amount, execution.receiveAsset, chain),
                secondary = network,
            )
            is SwapHistoryReceive.Estimated -> Row(
                title = R.string.swap_history_estimated_receive,
                value = formatAmount(receive.amount, execution.receiveAsset, chain),
                secondary = network,
            )
            is SwapHistoryReceive.Refunded, SwapHistoryReceive.Unknown -> Row(title = R.string.swap_history_received, value = "—", secondary = network)
        }
    }

    private fun formatAmount(amount: BigDecimal, asset: FullChainAssetId, chain: Chain?): CharSequence {
        val symbol = chain?.assetsById?.get(asset.assetId)?.symbol
            ?: TokenSymbol(resourceManager.getString(R.string.swap_history_unknown_token))
        return tokenFormatter.formatToken(amount, symbol, TokenConfig(useAbbreviation = false))
    }

    private fun addressAction(address: String, chain: Chain?): Action {
        return if (chain == null) Action.Copy(address) else Action.External(type = ExternalActions.Type.Address(address), chain = chain)
    }

    private fun transactionAction(hash: String, chain: Chain?, simulated: Boolean): Action {
        return if (simulated || chain == null) Action.Copy(hash) else Action.External(type = ExternalActions.Type.Extrinsic(hash), chain = chain)
    }
}
