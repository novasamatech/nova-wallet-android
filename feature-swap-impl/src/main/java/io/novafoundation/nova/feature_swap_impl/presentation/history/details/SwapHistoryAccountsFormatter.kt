package io.novafoundation.nova.feature_swap_impl.presentation.history.details

import io.novafoundation.nova.common.utils.ellipsizeMiddle
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.domain.model.addressIn
import io.novafoundation.nova.feature_account_api.presenatation.actions.ExternalActions
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryRecord
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapHistoryStep
import io.novafoundation.nova.feature_swap_impl.presentation.execution.SwapExecutionRecipientFormatter
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Action
import io.novafoundation.nova.feature_swap_impl.presentation.history.details.SwapHistoryDetailsModel.Row
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import javax.inject.Inject

internal class SwapHistoryAccountsFormatter @Inject constructor(
    private val accountRepository: AccountRepository,
    private val recipientFormatter: SwapExecutionRecipientFormatter,
) {

    suspend fun format(record: SwapHistoryRecord, chains: Map<ChainId, Chain>): List<Row> {
        val owner = runCatchingCancellable { accountRepository.getMetaAccount(record.id.metaAccountId) }.getOrNull()
        val inputChain = chains[record.assetIn.chainId]
        val outputChain = chains[record.assetOut.chainId]
        val external = record.externalExecution
        val sourceAddress = when (record.steps.first()) {
            is SwapHistoryStep.ExchangerA -> external?.signingAddress ?: owner.addressOrNull(inputChain)
            is SwapHistoryStep.OnChain -> owner.addressOrNull(inputChain)
        }
        val payoutAddress = external?.payoutAddress ?: owner.addressOrNull(outputChain)
        val rows = mutableListOf<Row>()
        owner?.let { rows += Row(title = R.string.common_wallet, value = it.name) }
        sourceAddress?.let { address ->
            val account = recipientFormatter.format(metaAccountId = record.id.metaAccountId, address = address, chain = inputChain)
            rows += Row(
                title = R.string.common_account,
                value = address.ellipsizeMiddle(4),
                action = addressAction(address, inputChain),
                icon = account.icon,
            )
        }
        payoutAddress?.let { address ->
            val recipient = recipientFormatter.format(metaAccountId = record.id.metaAccountId, address = address, chain = outputChain)
            rows += Row(
                title = R.string.wallet_recipient,
                value = recipient.primary,
                secondary = recipient.secondary,
                action = addressAction(address, outputChain),
                icon = recipient.icon,
            )
        }
        return rows
    }

    private suspend fun MetaAccount?.addressOrNull(chain: Chain?): String? {
        if (this == null || chain == null) return null

        return runCatchingCancellable { addressIn(chain) }.getOrNull()
    }

    private fun addressAction(address: String, chain: Chain?): Action {
        return if (chain == null) {
            Action.Info(title = R.string.common_address, value = address)
        } else {
            Action.External(type = ExternalActions.Type.Address(address), chain = chain)
        }
    }
}
