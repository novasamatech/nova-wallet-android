package io.novafoundation.nova.feature_wallet_api.data.network.crosschain

import io.novafoundation.nova.common.utils.instanceOf
import io.novasama.substrate_sdk_android.extensions.toHexString
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.GenericEvent

/** The message ID emitted by the extrinsic, never inferred from an account balance. */
fun sentXcmMessageId(events: List<GenericEvent.Instance>): String? {
    val sent = events.filter { it.instanceOf("PolkadotXcm", "Sent") || it.instanceOf("XcmPallet", "Sent") }
    if (sent.size == 1) return xcmMessageId(sent.single().arguments.lastOrNull())
    if (sent.isNotEmpty()) return null
    val queued = events.filter {
        it.instanceOf("XcmpQueue", "XcmpMessageSent") || it.instanceOf("ParachainSystem", "UpwardMessageSent")
    }
    return queued.singleOrNull()?.arguments?.firstOrNull()?.let(::xcmMessageId)
}

/** A neighbouring message must never lend its deposit to this transfer. */
fun processedXcmEvents(events: List<GenericEvent.Instance>, messageId: String): XcmMessageResult? {
    var messageStart = 0
    events.forEachIndexed { index, event ->
        val processed = event.instanceOf("MessageQueue", "Processed")
        val success = event.instanceOf("XcmpQueue", "Success")
        val failure = event.instanceOf("XcmpQueue", "Fail") || event.instanceOf("MessageQueue", "ProcessingFailed")
        if (processed || success || failure) {
            val matches = xcmMessageId(event.arguments.firstOrNull())?.equals(messageId, ignoreCase = true) == true
            if (matches) {
                return when {
                    failure || processed && event.arguments.lastOrNull() == false -> XcmMessageResult.Failed
                    success || processed && event.arguments.lastOrNull() == true -> XcmMessageResult.Success(events.subList(messageStart, index))
                    else -> null
                }
            }
            messageStart = index + 1
        }
    }
    return null
}

private fun xcmMessageId(value: Any?): String? = when (value) {
    is ByteArray -> value.takeIf { it.size == 32 }?.toHexString()
    is String -> value.takeIf { it.startsWith("0x") && it.length == 66 }
    else -> null
}
