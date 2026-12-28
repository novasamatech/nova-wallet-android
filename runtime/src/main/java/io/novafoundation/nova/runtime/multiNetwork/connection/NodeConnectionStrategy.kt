package io.novafoundation.nova.runtime.multiNetwork.connection

import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.flow.Flow

internal interface NodeConnectionStrategy {

    enum class ErrorAction {
        DELIVER, SWITCH_NODE, RETRY_PENDING
    }

    fun connectionFlow(chain: Chain, node: NodeWithSaturatedUrl): Flow<NodeWithSaturatedUrl>

    fun onRpcError(code: Int): ErrorAction
}
