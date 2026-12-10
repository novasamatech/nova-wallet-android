package io.novafoundation.nova.core_db.model.operation

import androidx.room.Embedded
import java.math.BigInteger

class OperationJoin(
    @Embedded(prefix = "o_")
    val base: OperationBaseLocal,
    @Embedded(prefix = "t_")
    val transfer: TransferTypeJoin?,
    @Embedded(prefix = "rd_")
    val directReward: DirectRewardTypeJoin?,
    @Embedded(prefix = "rp_")
    val poolReward: PoolRewardTypeJoin?,
    @Embedded(prefix = "s_")
    val swap: SwapTypeJoin?,
    @Embedded(prefix = "e_")
    val extrinsic: ExtrinsicTypeJoin?,
    val evmBlockHash: String? = null,
    val evmBlockNumber: BigInteger? = null
)

class SwapOperationJoin(
    @Embedded(prefix = "o_")
    val base: OperationBaseLocal,
    @Embedded(prefix = "s_")
    val swap: SwapTypeJoin,
) {

    fun asOperationJoin(): OperationJoin {
        return OperationJoin(
            base = base,
            transfer = null,
            directReward = null,
            poolReward = null,
            swap = swap,
            extrinsic = null,
        )
    }
}

class TransferOperationJoin(
    @Embedded(prefix = "o_")
    val base: OperationBaseLocal,
    @Embedded(prefix = "t_")
    val transfer: TransferTypeJoin,
)
