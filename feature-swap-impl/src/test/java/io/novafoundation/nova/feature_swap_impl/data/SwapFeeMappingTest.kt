package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.core_db.model.SwapFeeLocal
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_swap_impl.domain.history.CreateSwapHistoryEntryParams
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SwapFeeMappingTest {

    private val asset = FullChainAssetId(chainId = "chain", assetId = 3)

    @Test
    fun `storage encoding preserves large amounts and distinct executing and signing accounts`() {
        val fee = CreateSwapHistoryEntryParams.Fee(
            segmentIndex = 2,
            asset = asset,
            amountInPlanks = BigInteger("340282366920938463463374607431768211455"),
            kind = CreateSwapHistoryEntryParams.Fee.Kind.SUBMISSION,
            submissionOrigin = SubmissionOrigin(
                executingAccount = ByteArray(32) { 1 },
                signingAccount = ByteArray(32) { 2 },
            ),
        )

        val local = mapSwapFeeToLocal(fee)

        assertEquals(2, local.segmentIndex)
        assertEquals(AssetAndChainId(chainId = "chain", assetId = 3), local.asset)
        assertEquals("340282366920938463463374607431768211455", local.amountInPlanks)
        assertEquals(SwapFeeLocal.Kind.SUBMISSION, local.kind)
        assertEquals("01".repeat(32), local.executingAccount)
        assertEquals("02".repeat(32), local.signingAccount)
    }

    @Test
    fun `zero fees and absent origins retain the existing storage representation for every kind`() {
        val kinds = mapOf(
            CreateSwapHistoryEntryParams.Fee.Kind.SUBMISSION to SwapFeeLocal.Kind.SUBMISSION,
            CreateSwapHistoryEntryParams.Fee.Kind.PAID_BY_ACCOUNT to SwapFeeLocal.Kind.PAID_BY_ACCOUNT,
            CreateSwapHistoryEntryParams.Fee.Kind.PAID_FROM_AMOUNT to SwapFeeLocal.Kind.PAID_FROM_AMOUNT,
            CreateSwapHistoryEntryParams.Fee.Kind.SERVICE_COMMISSION to SwapFeeLocal.Kind.SERVICE_COMMISSION,
        )
        kinds.forEach { (kind, localKind) ->
            val fee = CreateSwapHistoryEntryParams.Fee(
                segmentIndex = 0,
                asset = asset,
                amountInPlanks = BigInteger.ZERO,
                kind = kind,
                submissionOrigin = null,
            )

            val local = mapSwapFeeToLocal(fee)

            assertEquals("0", local.amountInPlanks)
            assertNull(local.displayAmountInPlanks)
            assertEquals(localKind, local.kind)
            assertNull(local.executingAccount)
            assertNull(local.signingAccount)
        }
    }
}
