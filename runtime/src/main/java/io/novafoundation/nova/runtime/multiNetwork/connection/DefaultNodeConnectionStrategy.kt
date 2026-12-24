package io.novafoundation.nova.runtime.multiNetwork.connection

import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.connection.NodeConnectionStrategy.ErrorAction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

private const val INFURA_ERROR_CODE = -32005
private const val ALCHEMY_ERROR_CODE = 429

private const val BLUST_CAPACITY_ERROR_CODE = -32098
private const val BLUST_RATE_LIMIT_ERROR_CODE = -32097

private const val ON_FINALITY_RATE_LIMIT_ERROR_CODE = -32029

private val RATE_LIMIT_ERROR_CODES = listOf(
    INFURA_ERROR_CODE,
    ALCHEMY_ERROR_CODE,
    BLUST_CAPACITY_ERROR_CODE,
    BLUST_RATE_LIMIT_ERROR_CODE,
    ON_FINALITY_RATE_LIMIT_ERROR_CODE
)

internal object DefaultNodeConnectionStrategy : NodeConnectionStrategy {

    override fun connectionFlow(chain: Chain, node: NodeWithSaturatedUrl): Flow<NodeWithSaturatedUrl> = flowOf(node)

    override fun onRpcError(code: Int): ErrorAction {
        return if (code in RATE_LIMIT_ERROR_CODES) ErrorAction.SWITCH_NODE else ErrorAction.DELIVER
    }
}
