package io.novafoundation.nova.feature_wallet_impl.data.network.model.request

import io.novafoundation.nova.common.data.network.subquery.SubQueryFilters
import io.novafoundation.nova.common.data.network.subquery.SubqueryExpressions.and
import io.novafoundation.nova.common.data.network.subquery.SubqueryExpressions.anyOf
import io.novafoundation.nova.common.data.network.subquery.SubqueryExpressions.not
import io.novafoundation.nova.common.data.network.subquery.SubqueryExpressions.or
import io.novafoundation.nova.common.utils.nullIfEmpty
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TransactionFilter
import io.novafoundation.nova.feature_wallet_impl.data.network.model.subQueryAssetId
import io.novafoundation.nova.runtime.ext.StakingTypeGroup
import io.novafoundation.nova.runtime.ext.group
import io.novafoundation.nova.runtime.ext.isSwapSupported
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain.Asset

const val SUBQUERY_POOL_REWARD_SECTION = "poolReward"

private class ModuleRestriction(
    val moduleName: String,
    val restrictedCalls: List<String>
) {
    companion object
}

private fun ModuleRestriction.Companion.ignoreSpecialOperationTypesExtrinsics() = listOf(
    ModuleRestriction(
        moduleName = "balances",
        restrictedCalls = listOf(
            "transfer",
            "transferKeepAlive",
            "transferAllowDeath",
            "forceTransfer",
            "transferAll"
        )
    ),
    ModuleRestriction(
        moduleName = "assetConversion",
        restrictedCalls = listOf(
            "swapExactTokensForTokens",
            "swapTokensForExactTokens",
        )
    )
)

/**
 * @param includePoolRewards whether nomination pool rewards and slashes are requested and matched by the
 * rewards filter. The caller decides it from the chain runtime (native token of a chain with the nomination
 * pools pallet); the `staking` list of [asset] deliberately takes no part in it and only selects the rewards
 * of the other staking types.
 */
class SubqueryHistoryRequest(
    accountAddress: String,
    legacyAccountAddress: String?,
    pageSize: Int = 1,
    cursor: String? = null,
    filters: Set<TransactionFilter>,
    asset: Asset,
    chain: Chain,
    includePoolRewards: Boolean,
) : SubQueryFilters {
    val query = """
    {
        query {
            historyElements(
                after: ${if (cursor == null) null else "\"$cursor\""},
                first: $pageSize,
                orderBy: TIMESTAMP_DESC,
                filter: { 
                    ${addressFilter(accountAddress, legacyAccountAddress)}
                    ${filters.toQueryFilter(asset, chain, includePoolRewards)}
                }
            ) {
                pageInfo {
                    startCursor,
                    endCursor
                },
                nodes {
                    id
                    timestamp
                    extrinsicHash
                    blockNumber
                    address
                    ${rewardsResponseSections(asset, includePoolRewards)}
                    extrinsic
                    ${transferResponseSection(asset.type)}
                    ${swapResponseSection(chain)}
                }
            }
        }
    }

    """.trimIndent()

    private fun addressFilter(accountAddress: String, legacyAccountAddress: String?): String {
        return if (legacyAccountAddress != null) {
            """address: { in: ["$accountAddress", "$legacyAccountAddress"] }"""
        } else {
            """address: { equalTo: "$accountAddress" }"""
        }
    }

    private fun Set<TransactionFilter>.toQueryFilter(asset: Asset, chain: Chain, includePoolRewards: Boolean): String {
        val additionalFilters = not(isIgnoredExtrinsic())

        val filtersExpressions = mapNotNull { it.filterExpression(asset, chain, includePoolRewards) }
        val userFilters = anyOf(filtersExpressions)

        return userFilters and additionalFilters
    }

    private fun TransactionFilter.filterExpression(asset: Asset, chain: Chain, includePoolRewards: Boolean): String? {
        return when (this) {
            TransactionFilter.TRANSFER -> transfersFilter(asset.type)
            TransactionFilter.REWARD -> rewardsFilter(asset, includePoolRewards)
            TransactionFilter.EXTRINSIC -> hasExtrinsic()
            TransactionFilter.SWAP -> swapFilter(chain, asset)
        }.nullIfEmpty()
    }

    private fun transferResponseSection(assetType: Asset.Type): String {
        return when (assetType) {
            Asset.Type.Native -> "transfer"
            else -> "assetTransfer"
        }
    }

    private fun swapResponseSection(chain: Chain): String {
        return if (chain.isSwapSupported()) {
            "swap"
        } else {
            ""
        }
    }

    private fun rewardsResponseSections(asset: Asset, includePoolRewards: Boolean): String {
        return rewardsSections(asset, includePoolRewards).joinToString(separator = "\n")
    }

    private fun rewardsSections(asset: Asset, includePoolRewards: Boolean): List<String> {
        val directStakingSections = asset.staking.mapNotNull { it.directStakingRewardSection() }
        val poolSections = listOfNotNull(SUBQUERY_POOL_REWARD_SECTION.takeIf { includePoolRewards })

        return directStakingSections + poolSections
    }

    private fun Asset.StakingType.directStakingRewardSection(): String? {
        return when (group()) {
            StakingTypeGroup.RELAYCHAIN,
            StakingTypeGroup.PARACHAIN,
            StakingTypeGroup.MYTHOS -> "reward"

            // Pool rewards are requested by includePoolRewards, not by the staking types of the config
            StakingTypeGroup.NOMINATION_POOL,
            StakingTypeGroup.UNSUPPORTED,
            StakingTypeGroup.BITTENSOR -> null
        }
    }

    private fun rewardsFilter(asset: Asset, includePoolRewards: Boolean): String {
        return anyOf(rewardsSections(asset, includePoolRewards).map { hasType(it) })
    }

    private fun transfersFilter(assetType: Asset.Type): String {
        return if (assetType == Asset.Type.Native) {
            hasType("transfer")
        } else {
            transferAssetHasId(assetType.subQueryAssetId())
        }
    }

    private fun swapFilter(chain: Chain, asset: Asset): String? {
        if (!chain.isSwapSupported()) return null

        val subQueryAssetId = asset.type.subQueryAssetId()
        return or(
            "swap".containsFilter("assetIdIn", subQueryAssetId),
            "swap".containsFilter("assetIdOut", subQueryAssetId)
        )
    }

    private fun hasExtrinsic() = hasType("extrinsic")

    private fun isIgnoredExtrinsic(): String {
        val exists = hasExtrinsic()

        val restrictedModulesList = ModuleRestriction.ignoreSpecialOperationTypesExtrinsics().map {
            val restrictedCallsExpressions = it.restrictedCalls.map(::callNamed)

            and(
                moduleNamed(it.moduleName),
                anyOf(restrictedCallsExpressions)
            )
        }

        val hasRestrictedModules = anyOf(restrictedModulesList)

        return and(
            exists,
            hasRestrictedModules
        )
    }

    private fun callNamed(callName: String) = "extrinsic: {contains: {call: \"$callName\"}}"
    private fun moduleNamed(moduleName: String) = "extrinsic: {contains: {module: \"$moduleName\"}}"
    private fun hasType(typeName: String) = "$typeName: {isNull: false}"

    private fun transferAssetHasId(assetId: String?): String {
        return "assetTransfer".containsFilter("assetId", assetId)
    }
}
