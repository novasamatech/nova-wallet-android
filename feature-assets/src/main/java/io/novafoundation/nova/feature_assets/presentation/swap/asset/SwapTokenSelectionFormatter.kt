package io.novafoundation.nova.feature_assets.presentation.swap.asset

import io.novasama.substrate_sdk_android.hash.isPositive
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.domain.model.LightMetaAccount.Type
import io.novafoundation.nova.feature_swap_api.domain.model.SwapRestrictionKind
import io.novafoundation.nova.common.list.toListWithHeaders
import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.presentation.getAssetIconOrFallback
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.images.asIcon
import io.novafoundation.nova.common.utils.images.asUrlIcon
import io.novafoundation.nova.feature_assets.R
import io.novafoundation.nova.feature_assets.domain.common.AssetWithNetwork
import io.novafoundation.nova.feature_assets.domain.swap.SwapTokenSection
import io.novafoundation.nova.feature_assets.domain.swap.SwapTokenSelectionData
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.AmountFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.formatAmountToAmountModel
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.AmountConfig
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId

class SwapTokenSelectionFormatter(
    private val resourceManager: ResourceManager,
    private val assetIconProvider: AssetIconProvider,
    private val amountFormatter: AmountFormatter
) {

    internal fun network(chain: Chain, selected: Boolean) = SwapNetworkFilter(
        chain.id,
        chain.name,
        chain.icon?.asUrlIcon() ?: R.drawable.ic_fallback_network_icon.asIcon(),
        selected
    )

    internal fun tokens(
        groups: Map<SwapTokenSection, List<AssetWithNetwork>>,
        data: SwapTokenSelectionData,
        selected: FullChainAssetId?,
        wallet: MetaAccount
    ): List<Any> = groups.toListWithHeaders(
        keyMapper = { section, _ ->
            SwapTokenHeader(
                when (section) {
                    SwapTokenSection.YOUR_TOKENS -> resourceManager.getString(R.string.swap_select_your_tokens)
                    SwapTokenSection.OTHER_TOKENS -> resourceManager.getString(R.string.swap_select_other_tokens)
                    SwapTokenSection.UNAVAILABLE -> resourceManager.getString(R.string.swap_select_unavailable)
                    SwapTokenSection.INCOMPATIBLE -> resourceManager.getString(R.string.swap_select_not_swappable, data.oppositeSymbol.orEmpty())
                }
            )
        },
        valueMapper = { item ->
            val asset = item.asset
            val id = asset.token.configuration.fullId
            val hasAccount = wallet.hasAccountIn(item.chain)
            val restriction = data.restrictionKind(id)
            SwapTokenRow(
                id = id,
                icon = assetIconProvider.getAssetIconOrFallback(asset.token.configuration.icon),
                title = asset.token.configuration.symbol.value,
                network = item.chain.name,
                needsAccount = !hasAccount && restriction == SwapRestrictionKind.NONE,
                amount = if (hasAccount && asset.totalInPlanks.isPositive()) {
                    amountFormatter.formatAmountToAmountModel(asset.transferable, asset, AmountConfig(includeAssetTicker = false))
                        .let { it.copy(fiat = it.fiat.takeIf { asset.token.coinRate != null }) }
                } else {
                    null
                },
                networkIcon = network(item.chain, false).icon,
                restrictionKind = restriction,
                selected = id == selected
            )
        }
    )

    internal fun accountWarning(type: Type, network: String, symbol: String, selectingPay: Boolean): SwapAccountWarning {
        val title = resourceManager.getString(R.string.swap_account_missing_title, network)
        val action = resourceManager.getString(if (selectingPay) R.string.swap_account_pay else R.string.swap_account_receive, symbol)
        val (icon, message) = when (type) {
            Type.LEDGER, Type.LEDGER_LEGACY ->
                R.drawable.ic_ledger to resourceManager.getString(R.string.swap_account_ledger, network, action)
            Type.POLKADOT_VAULT, Type.PARITY_SIGNER -> {
                val name = resourceManager.getString(if (type == Type.POLKADOT_VAULT) R.string.account_polkadot_vault else R.string.account_parity_signer)
                R.drawable.ic_parity_signer to resourceManager.getString(R.string.swap_account_vault, name, network, action)
            }
            Type.WATCH_ONLY -> R.drawable.ic_key_missing to resourceManager.getString(R.string.swap_account_watch_only, action)
            Type.PROXIED -> R.drawable.ic_proxy to resourceManager.getString(R.string.swap_account_unavailable, action)
            Type.MULTISIG -> R.drawable.ic_multisig to resourceManager.getString(R.string.swap_account_unavailable, action)
            Type.SECRETS -> error("Local wallets can create or import an account")
        }

        return SwapAccountWarning(title = title, message = message, icon = icon)
    }
}
