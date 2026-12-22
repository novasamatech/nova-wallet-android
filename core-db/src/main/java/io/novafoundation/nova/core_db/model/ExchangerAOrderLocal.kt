package io.novafoundation.nova.core_db.model

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import io.novafoundation.nova.core_db.model.chain.account.MetaAccountLocal
import java.math.BigInteger

@Entity(
    tableName = "exchanger_a_orders",
    primaryKeys = ["metaId", "orderAttemptId"],
    foreignKeys = [
        ForeignKey(entity = MetaAccountLocal::class, parentColumns = ["id"], childColumns = ["metaId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index(value = ["created_orderId"], unique = true)]
)
data class ExchangerAOrderLocal(
    val metaId: Long,
    val orderAttemptId: String,
    val payChainId: String,
    val payAssetId: Int,
    val receiveChainId: String,
    val receiveAssetId: Int,
    val exchangerPayAssetId: Int,
    val exchangerReceiveAssetId: Int,
    val payAmount: String,
    val estimatedReceiveAmount: String,
    val payoutAddress: String,
    val refundAddress: String,
    @Embedded(prefix = "created_") val created: Created? = null,
    @Embedded(prefix = "reviewed_") val reviewedDeposit: ReviewedDeposit? = null,
    @Embedded(prefix = "submission_") val submission: Submission? = null,
    val createdAt: Long? = null,
) {
    data class Created(
        val orderId: String,
        @Embedded val deposit: Deposit?,
        val blockReason: BlockReason? = null,
        @Embedded val amounts: Amounts? = null,
        val encryptedOrderKey: String? = null,
    ) {
        init {
            // A later refusal can close a previously usable order. Keep the original instructions for history.
            val valid = when {
                deposit != null -> amounts != null
                blockReason == null -> false
                blockReason == BlockReason.OUTSIDE_SWAP_LIMITS -> amounts != null
                else -> amounts == null
            }
            require(valid) { "Inconsistent deposit instructions and amounts for block reason $blockReason" }
        }

        override fun toString(): String = "Created(<redacted>)"
    }

    data class Deposit(
        val pollAfterSeconds: Int,
        val depositAddress: String,
    )

    data class Amounts(
        val payAmount: String,
        val receiveAmount: String,
    )

    data class ReviewedDeposit(
        val specifiedSide: SpecifiedSide,
        val requestedAmount: BigInteger,
        val amountLimit: BigInteger,
        val feeAssetId: Int,
        val feeAmount: BigInteger,
        val confirmedAt: Long,
        val signingAddress: String? = null,
    )

    enum class SpecifiedSide {
        PAY, RECEIVE
    }

    data class Submission(
        val state: State,
        val signingOwner: String,
        val attempt: Int,
        val transactionHash: String? = null,
    ) {
        enum class State {
            SIGNING, BROADCASTING, CANCELLED, REJECTED, SUBMITTED
        }
    }

    enum class BlockReason {
        INCOMPLETE_RESPONSE, INVALID_AMOUNT, ADDRESS_MISMATCH, INVALID_DEPOSIT_ADDRESS, NOT_AWAITING_DEPOSIT, OUTSIDE_SWAP_LIMITS
    }
}
