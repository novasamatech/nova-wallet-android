package io.novafoundation.nova.runtime.multiNetwork.runtime

import io.novafoundation.nova.common.data.network.runtime.binding.bindGenericCallList
import io.novafoundation.nova.common.utils.composeCall
import io.novafoundation.nova.common.utils.toHex
import io.novafoundation.nova.runtime.multiNetwork.runtime.types.custom.vote.Conviction
import io.novafoundation.nova.runtime.multiNetwork.runtime.types.custom.vote.Vote
import io.novasama.substrate_sdk_android.runtime.definitions.types.composite.DictEnum
import io.novasama.substrate_sdk_android.runtime.definitions.types.composite.Struct
import io.novasama.substrate_sdk_android.runtime.definitions.types.fromHex
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.GenericCall
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigInteger

/**
 * Calls the wallet nests in swap, staking and governance flows.
 * Expected bytes are encoded with py-scale-codec and accepted by `TransactionPaymentCallApi_query_call_info` of the live runtime
 */
class NestedCallsAssetHubTest {

    private val accountId = ByteArray(32) { 0x11 }

    private val address = DictEnum.Entry("Id", accountId)

    private val amount = BigInteger("10000000000")

    private val runtime = createRuntimeFromMetadata("polkadot-asset-hub-2008000-v15")

    @Test
    fun `should decode and encode back swap with commission transfer`() {
        val swapHex = "0x28020837030801000002043205011f00e40b5402000000000000000000000001000000000000000000000000000000111111111111111111111111" +
            "1111111111111111111111111111111111111111013209011f001111111111111111111111111111111111111111111111111111111111111111a10f"
        val batch = GenericCall.fromHex(runtime, swapHex)
        val (swap, commission) = bindGenericCallList(batch.arguments["calls"])

        assertEquals("swap_exact_tokens_for_tokens", swap.function.name)
        assertEquals(amount, swap.arguments["amount_in"])
        assertEquals("transfer_keep_alive", commission.function.name)
        assertEquals(BigInteger.valueOf(1000), commission.arguments["amount"])
        assertEquals(swapHex, batch.toHex(runtime))
    }

    @Test
    fun `should encode votes for several referenda`() {
        val votes = listOf(
            voteCall(referendumIndex = 1, vote = Vote(aye = true, conviction = Conviction.Locked1x)),
            voteCall(referendumIndex = 2, vote = Vote(aye = false, conviction = Conviction.None))
        )

        assertEquals(
            "0x2802083d0004008100e40b540200000000000000000000003d0008000000e40b54020000000000000000000000",
            batchAll(votes).toHex(runtime)
        )
    }

    @Test
    fun `should encode start of direct staking`() {
        val bond = runtime.composeCall("Staking", "bond", mapOf("value" to amount, "payee" to DictEnum.Entry("Staked", null)))

        assertEquals(
            "0x28020859000700e40b540200590504001111111111111111111111111111111111111111111111111111111111111111",
            batchAll(listOf(bond, nominateCall())).toHex(runtime)
        )
    }

    @Test
    fun `should encode change of validators via proxy`() {
        val arguments = mapOf(
            "real" to address,
            "force_proxy_type" to DictEnum.Entry("Staking", null),
            "call" to nominateCall()
        )

        assertEquals(
            "0x2a000011111111111111111111111111111111111111111111111111111111111111110108" +
                "590504001111111111111111111111111111111111111111111111111111111111111111",
            runtime.composeCall("Proxy", "proxy", arguments).toHex(runtime)
        )
    }

    private fun voteCall(referendumIndex: Long, vote: Vote): GenericCall.Instance {
        val accountVote = DictEnum.Entry("Standard", Struct.Instance(mapOf("vote" to vote, "balance" to amount)))

        return runtime.composeCall(
            moduleName = "ConvictionVoting",
            callName = "vote",
            arguments = mapOf("poll_index" to BigInteger.valueOf(referendumIndex), "vote" to accountVote)
        )
    }

    private fun nominateCall(): GenericCall.Instance {
        return runtime.composeCall("Staking", "nominate", mapOf("targets" to listOf(address)))
    }

    private fun batchAll(calls: List<GenericCall.Instance>): GenericCall.Instance {
        return runtime.composeCall("Utility", "batch_all", mapOf("calls" to calls))
    }
}
