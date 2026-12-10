package io.novafoundation.nova.core_db.model

data class SwapFeeLocal(
    val segmentIndex: Int,
    val asset: AssetAndChainId,
    val amountInPlanks: String,
    val kind: Kind,
    val executingAccount: String?,
    val signingAccount: String?,
) {

    enum class Kind { SUBMISSION, PAID_BY_ACCOUNT, PAID_FROM_AMOUNT, SERVICE_COMMISSION }
}
