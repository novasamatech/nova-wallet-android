package io.novafoundation.nova.runtime.multiNetwork.runtime

import io.novafoundation.nova.common.data.network.runtime.binding.bindGenericCall
import io.novafoundation.nova.common.data.network.runtime.binding.bindGenericCallList
import io.novafoundation.nova.common.utils.composeCall
import io.novafoundation.nova.common.utils.toHex
import io.novasama.substrate_sdk_android.extensions.fromHex
import io.novasama.substrate_sdk_android.runtime.definitions.types.composite.DictEnum
import io.novasama.substrate_sdk_android.runtime.definitions.types.composite.Struct
import io.novasama.substrate_sdk_android.runtime.definitions.types.fromHex
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.GenericCall
import io.novasama.substrate_sdk_android.runtime.metadata.createRequest
import io.novasama.substrate_sdk_android.runtime.metadata.method
import io.novasama.substrate_sdk_android.runtime.metadata.runtimeApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.math.BigInteger

/**
 * Expected bytes are encoded with py-scale-codec from the metadata of the same runtimes.
 * Live nodes accepted them: `TransactionPaymentCallApi_query_call_info` on Asset Hub, `DryRunApi_dry_run_call` on both networks
 */
@RunWith(Parameterized::class)
class NestedCallsRuntimeTest(private val network: TestNetwork) {

    class TestNetwork(
        val metadataFile: String,
        val proxiedAccount: Any,
        val batchAllHex: String,
        val proxyHex: String,
        val multisigHex: String,
        val dryRunHex: String
    ) {

        override fun toString() = metadataFile
    }

    companion object {

        private val accountId = ByteArray(32) { 0x11 }

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun networks() = listOf(
            // Describes `RuntimeCall` twice: directly and via `CachedCall<RuntimeCall>`
            TestNetwork(
                metadataFile = "polkadot-asset-hub-2008000-v15",
                proxiedAccount = DictEnum.Entry("Id", accountId),
                batchAllHex = "0x280208000704010007080203",
                proxyHex = "0x2a000011111111111111111111111111111111111111111111111111111111111111110000070401",
                multisigHex = "0x2901020004111111111111111111111111111111111111111111111111111111111111111100000704010404",
                dryRunHex = "0x000111111111111111111111111111111111111111111111111111111111111111110007040104000000"
            ),
            // Describes `RuntimeCall` once
            TestNetwork(
                metadataFile = "hydration-465-v15",
                proxiedAccount = accountId,
                batchAllHex = "0x0d0208010704010107080203",
                proxyHex = "0x1d0011111111111111111111111111111111111111111111111111111111111111110001070401",
                multisigHex = "0x1f01020004111111111111111111111111111111111111111111111111111111111111111100010704010404",
                dryRunHex = "0x010111111111111111111111111111111111111111111111111111111111111111110107040104000000"
            )
        )
    }

    private val runtime by lazy { createRuntimeFromMetadata(network.metadataFile) }

    @Test
    fun `should encode batch`() {
        val batch = runtime.composeCall("Utility", "batch_all", mapOf("calls" to listOf(remark("0x01"), remark("0x0203"))))

        assertEquals(network.batchAllHex, batch.toHex(runtime))
    }

    @Test
    fun `should encode proxy call`() {
        val arguments = mapOf("real" to network.proxiedAccount, "force_proxy_type" to null, "call" to remark("0x01"))
        val proxyCall = runtime.composeCall("Proxy", "proxy", arguments)

        assertEquals(network.proxyHex, proxyCall.toHex(runtime))
    }

    @Test
    fun `should encode multisig call`() {
        val multisigCall = runtime.composeCall(
            moduleName = "Multisig",
            callName = "as_multi",
            arguments = mapOf(
                "threshold" to BigInteger.valueOf(2),
                "other_signatories" to listOf(accountId),
                "maybe_timepoint" to null,
                "call" to remark("0x01"),
                "max_weight" to Struct.Instance(mapOf("refTime" to BigInteger.ONE, "proofSize" to BigInteger.ONE))
            )
        )

        assertEquals(network.multisigHex, multisigCall.toHex(runtime))
    }

    @Test
    fun `should decode calls inside batch`() {
        val batch = GenericCall.fromHex(runtime, network.batchAllHex)
        val (firstCall, secondCall) = bindGenericCallList(batch.arguments["calls"])

        assertRemark("0x01", firstCall)
        assertRemark("0x0203", secondCall)
    }

    @Test
    fun `should decode call inside proxy`() {
        val proxyCall = GenericCall.fromHex(runtime, network.proxyHex)

        assertRemark("0x01", bindGenericCall(proxyCall.arguments["call"]))
    }

    @Test
    fun `should decode call inside multisig`() {
        val multisigCall = GenericCall.fromHex(runtime, network.multisigHex)

        assertRemark("0x01", bindGenericCall(multisigCall.arguments["call"]))
    }

    @Test
    fun `should encode call for dry run`() {
        val arguments = mapOf(
            "origin" to DictEnum.Entry("system", DictEnum.Entry("Signed", accountId)),
            "call" to remark("0x01"),
            "result_xcms_version" to BigInteger.valueOf(4)
        )
        val request = runtime.metadata.runtimeApi("DryRunApi").method("dry_run_call").createRequest(runtime, arguments)

        assertEquals(network.dryRunHex, request.params.last())
    }

    private fun remark(contentHex: String): GenericCall.Instance {
        return runtime.composeCall("System", "remark_with_event", mapOf("remark" to contentHex.fromHex()))
    }

    private fun assertRemark(expectedContentHex: String, actual: GenericCall.Instance) {
        assertEquals("System", actual.module.name)
        assertEquals("remark_with_event", actual.function.name)
        assertArrayEquals(expectedContentHex.fromHex(), actual.arguments["remark"] as ByteArray)
    }
}
