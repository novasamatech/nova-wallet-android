package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.common.data.network.subquery.SubQueryNodes
import io.novafoundation.nova.common.data.network.subquery.SubQueryResponse
import retrofit2.http.Body
import retrofit2.http.POST
import retrofit2.http.Url

interface DepositBlockApi {

    @POST
    suspend fun find(@Url url: String, @Body request: Request): SubQueryResponse<Result>

    class Request(val variables: Variables) {

        val query = """
            query DepositBlock(${'$'}hash: String!, ${'$'}addresses: [String!]!) {
                historyElements(first: 1, filter: { address: { in: ${'$'}addresses }, extrinsicHash: { equalTo: ${'$'}hash } }) {
                    nodes { blockNumber }
                }
            }
        """.trimIndent()
    }

    class Variables(val hash: String, val addresses: List<String>)

    class Result(val historyElements: SubQueryNodes<Block>)

    class Block(val blockNumber: Int)
}
