package io.novafoundation.nova.feature_wallet_impl.data.network.crosschain

import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.XcmMessageResult
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.processedXcmEvents
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.sentXcmMessageId
import io.novasama.substrate_sdk_android.extensions.toHexString
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.GenericEvent
import io.novasama.substrate_sdk_android.runtime.metadata.module.Event
import io.novasama.substrate_sdk_android.runtime.metadata.module.Module
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock
import io.novafoundation.nova.test_shared.whenever

class XcmTransferEventsTest {

    private val firstId = ByteArray(32) { 1 }

    private val secondId = ByteArray(32) { 2 }

    @Test
    fun `only the signed extrinsic sent message is selected`() {
        val sent = event("PolkadotXcm", "Sent", listOf(null, null, null, firstId))
        assertEquals(firstId.toHexString(), sentXcmMessageId(listOf(sent)))
        assertNull(sentXcmMessageId(emptyList()))
        assertNull(sentXcmMessageId(listOf(sent, sent)))
    }

    @Test
    fun `unrelated successful message does not confirm this transfer`() {
        val deposit = event("Balances", "Deposit", emptyList())
        val processed = event("MessageQueue", "Processed", listOf(secondId, null, null, true))
        assertNull(processedXcmEvents(listOf(deposit, processed), firstId.toHexString()))
    }

    @Test
    fun `neighbouring message cannot lend its deposit to this transfer`() {
        val otherDeposit = event("Balances", "Deposit", listOf("other"))
        val otherMessage = event("MessageQueue", "Processed", listOf(secondId, null, null, true))
        val ownDeposit = event("Balances", "Deposit", listOf("own"))
        val ownMessage = event("MessageQueue", "Processed", listOf(firstId, null, null, true))
        val events = listOf(otherDeposit, otherMessage, ownDeposit, ownMessage)
        assertEquals(XcmMessageResult.Success(listOf(ownDeposit)), processedXcmEvents(events, firstId.toHexString()))
    }

    @Test
    fun `failed message cannot expose deposited funds for the next step`() {
        val deposit = event("Balances", "Deposit", emptyList())
        val processed = event("MessageQueue", "Processed", listOf(firstId, null, null, false))
        assertEquals(XcmMessageResult.Failed, processedXcmEvents(listOf(deposit, processed), firstId.toHexString()))
    }

    @Test
    fun `successful empty message and missing success flag cannot prove delivery failure`() {
        val success = event("MessageQueue", "Processed", listOf(firstId, null, null, true))
        val missing = event("MessageQueue", "Processed", listOf(firstId, null))
        assertEquals(XcmMessageResult.Success(emptyList()), processedXcmEvents(listOf(success), firstId.toHexString()))
        assertNull(processedXcmEvents(listOf(missing), firstId.toHexString()))
    }

    @Test
    fun `legacy xcmp success is correlated by message hash`() {
        val deposit = event("Balances", "Deposit", emptyList())
        val processed = event("XcmpQueue", "Success", listOf(firstId, null))
        assertEquals(XcmMessageResult.Success(listOf(deposit)), processedXcmEvents(listOf(deposit, processed), firstId.toHexString()))
    }

    @Test
    fun `upward message hash can identify a parachain to relay transfer`() {
        val sent = event("ParachainSystem", "UpwardMessageSent", listOf(firstId))
        assertEquals(firstId.toHexString(), sentXcmMessageId(listOf(sent)))
    }

    private fun event(moduleName: String, name: String, arguments: List<Any?>): GenericEvent.Instance {
        val module = mock(Module::class.java)
        whenever(module.name).thenReturn(moduleName)
        val event = Event(name = name, index = 0 to 0, arguments = emptyList(), documentation = emptyList())
        return GenericEvent.Instance(module = module, event = event, arguments = arguments)
    }
}
