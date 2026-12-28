package io.novafoundation.nova.feature_wallet_api.data.network.crosschain

import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.GenericEvent

sealed interface XcmMessageResult {

    data class Success(val events: List<GenericEvent.Instance>) : XcmMessageResult

    data object Failed : XcmMessageResult
}
