package io.novafoundation.nova.feature_wallet_impl.data.network.model.response

/**
 * Body of a GraphQL response that carries errors instead of data. Every field and every error can be absent.
 */
class SubqueryErrorResponse(val errors: List<Error?>?) {

    class Error(
        val message: String?,
        val extensions: Extensions?
    ) {

        class Extensions(val code: String?)
    }
}
