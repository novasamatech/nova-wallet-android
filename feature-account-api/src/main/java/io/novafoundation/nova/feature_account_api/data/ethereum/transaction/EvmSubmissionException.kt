package io.novafoundation.nova.feature_account_api.data.ethereum.transaction

sealed class EvmSubmissionException(val hash: String, message: String, cause: Throwable? = null) : Exception(message, cause) {

    class Pending(hash: String, cause: Throwable? = null) : EvmSubmissionException(hash, "EVM transaction is still pending", cause)

    class Rejected(hash: String, cause: Throwable) : EvmSubmissionException(hash, "EVM transaction was rejected", cause)

    class Reverted(hash: String) : EvmSubmissionException(hash, "EVM transaction reverted")

    class Dropped(hash: String) : EvmSubmissionException(hash, "EVM transaction was dropped")
}
