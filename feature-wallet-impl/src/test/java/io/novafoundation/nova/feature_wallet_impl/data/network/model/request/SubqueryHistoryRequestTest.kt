package io.novafoundation.nova.feature_wallet_impl.data.network.model.request

import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TransactionFilter
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain.Asset.StakingType
import io.novafoundation.nova.test_shared.whenever
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock

class SubqueryHistoryRequestTest {

    private val chain = mock(Chain::class.java)

    private val asset = mock(Chain.Asset::class.java)

    @Before
    fun setup() {
        whenever(chain.swap).thenReturn(emptyList())
        whenever(asset.type).thenReturn(Chain.Asset.Type.Native)
        whenever(asset.staking).thenReturn(emptyList())
    }

    @Test
    fun `pool rewards are requested and filtered without any staking type in the config`() {
        val query = query(includePoolRewards = true)

        assertEquals(listOf(POOL_REWARD), query.rewardSections())
        assertTrue(POOL_REWARD_FILTER in query)
        assertFalse(DIRECT_REWARD_FILTER in query)
    }

    @Test
    fun `nomination pools in the config do not request pool rewards on their own`() {
        whenever(asset.staking).thenReturn(listOf(StakingType.NOMINATION_POOLS))

        val query = query(includePoolRewards = false)

        assertEquals(emptyList<String>(), query.rewardSections())
        assertFalse(POOL_REWARD_FILTER in query)
    }

    @Test
    fun `nomination pools in the config do not request pool rewards twice`() {
        whenever(asset.staking).thenReturn(listOf(StakingType.NOMINATION_POOLS))

        val query = query(includePoolRewards = true)

        assertEquals(listOf(POOL_REWARD), query.rewardSections())
    }

    @Test
    fun `direct staking rewards keep following the config`() {
        whenever(asset.staking).thenReturn(listOf(StakingType.RELAYCHAIN))

        val withoutPools = query(includePoolRewards = false)
        val withPools = query(includePoolRewards = true)

        assertEquals(listOf(DIRECT_REWARD), withoutPools.rewardSections())
        assertTrue(DIRECT_REWARD_FILTER in withoutPools)
        assertFalse(POOL_REWARD_FILTER in withoutPools)

        assertEquals(listOf(DIRECT_REWARD, POOL_REWARD), withPools.rewardSections())
        assertTrue(DIRECT_REWARD_FILTER in withPools)
        assertTrue(POOL_REWARD_FILTER in withPools)
    }

    private fun query(includePoolRewards: Boolean): String {
        return SubqueryHistoryRequest(
            accountAddress = "address",
            legacyAccountAddress = null,
            pageSize = 10,
            cursor = null,
            filters = TransactionFilter.values().toSet(),
            asset = asset,
            chain = chain,
            includePoolRewards = includePoolRewards
        ).query
    }

    private fun String.rewardSections(): List<String> {
        val requestedNodeFields = substringAfter("nodes {").lines().map(String::trim)

        return requestedNodeFields.filter { it == DIRECT_REWARD || it == POOL_REWARD }
    }

    private companion object {

        const val DIRECT_REWARD = "reward"
        const val POOL_REWARD = "poolReward"

        const val DIRECT_REWARD_FILTER = "reward: {isNull: false}"
        const val POOL_REWARD_FILTER = "poolReward: {isNull: false}"
    }
}
