package io.novafoundation.nova.feature_swap_api.domain.swap

import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Identifies one opening of the swap form across the form and its token picker scopes. */
class SwapFlowSession(val id: String = UUID.randomUUID().toString()) : AbstractCoroutineContextElement(Key) {

    companion object Key : CoroutineContext.Key<SwapFlowSession>
}
