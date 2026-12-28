package io.novafoundation.nova.feature_swap_impl.presentation.execution

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.ellipsizeMiddle
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.presenatation.account.wallet.WalletModel
import io.novafoundation.nova.feature_account_api.presenatation.account.wallet.WalletUiUseCase
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.presentation.execution.model.SwapExecutionRecipient
import io.novafoundation.nova.runtime.ext.accountIdOrNull
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import javax.inject.Inject

internal class SwapExecutionRecipientFormatter @Inject constructor(
    private val accountRepository: AccountRepository,
    private val walletUiUseCase: WalletUiUseCase,
    private val resourceManager: ResourceManager,
) {

    suspend fun format(metaAccountId: Long, address: String, chain: Chain?): SwapExecutionRecipient {
        val shortAddress = address.ellipsizeMiddle(4).toString()
        val wallet = chain?.let { ownerWallet(metaAccountId, address, it) }
        val secondary = when {
            chain == null -> null
            wallet == null -> chain.name
            else -> resourceManager.getString(R.string.swap_operations_summary, shortAddress, chain.name)
        }

        return SwapExecutionRecipient(
            address = address,
            primary = wallet?.name ?: shortAddress,
            secondary = secondary,
            icon = wallet?.icon,
        )
    }

    private suspend fun ownerWallet(metaAccountId: Long, address: String, chain: Chain): WalletModel? {
        return runCatchingCancellable {
            val owner = accountRepository.getMetaAccount(metaAccountId)
            val accountId = owner.accountIdIn(chain) ?: return@runCatchingCancellable null
            if (!accountId.contentEquals(chain.accountIdOrNull(address))) return@runCatchingCancellable null

            walletUiUseCase.walletUiFor(owner)
        }.getOrNull()
    }
}
