package io.novafoundation.nova.feature_swap_impl.domain.history

import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFeeBase
import io.novafoundation.nova.feature_swap_api.domain.model.FeeWithLabel
import io.novafoundation.nova.feature_swap_api.domain.model.SubmissionFeeWithLabel
import io.novafoundation.nova.feature_swap_api.domain.model.fee.AtomicSwapOperationFee
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.whenever
import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock

class SwapHistoryFeesTest {

    private val asset = mock(Chain.Asset::class.java).also {
        whenever(it.chainId).thenReturn("chain")
        whenever(it.id).thenReturn(3)
    }

    private val origin = SubmissionOrigin(executingAccount = byteArrayOf(1), signingAccount = byteArrayOf(2))

    private val deliveryOrigin = SubmissionOrigin.singleOrigin(byteArrayOf(3))

    private val operationFee = mock(AtomicSwapOperationFee::class.java)

    @Test
    fun `all fee kinds preserve typed amounts assets and their own submission origins`() {
        val amount = BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE)
        val submission = SubstrateFee(amount = amount, submissionOrigin = origin, asset = asset)
        val delivery = SubstrateFee(amount = BigInteger.TEN, submissionOrigin = deliveryOrigin, asset = asset)
        val withdrawn = SubstrateFeeBase(amount = BigInteger.ZERO, asset = asset)
        val commission = SubstrateFeeBase(amount = BigInteger.ONE, asset = asset)
        whenever(operationFee.submissionFee).thenReturn(SubmissionFeeWithLabel(fee = submission))
        whenever(operationFee.postSubmissionFees).thenReturn(
            AtomicSwapOperationFee.PostSubmissionFees(
                paidByAccount = listOf(SubmissionFeeWithLabel(fee = delivery)),
                paidFromAmount = listOf(FeeWithLabel(fee = withdrawn, debugLabel = "Deduction")),
            )
        )
        whenever(operationFee.serviceCommission).thenReturn(commission)

        val fees = operationFee.historyFees(segmentIndex = 2)

        assertEquals(
            listOf(
                CreateSwapHistoryEntryParams.Fee.Kind.SUBMISSION,
                CreateSwapHistoryEntryParams.Fee.Kind.PAID_BY_ACCOUNT,
                CreateSwapHistoryEntryParams.Fee.Kind.PAID_FROM_AMOUNT,
                CreateSwapHistoryEntryParams.Fee.Kind.SERVICE_COMMISSION,
            ),
            fees.map { it.kind }
        )
        assertEquals(listOf(amount, BigInteger.TEN, BigInteger.ZERO, BigInteger.ONE), fees.map { it.amountInPlanks })
        assertEquals(List(4) { asset.fullId }, fees.map { it.asset })
        assertEquals(List(4) { 2 }, fees.map { it.segmentIndex })
        assertEquals(origin, fees[0].submissionOrigin)
        assertEquals(deliveryOrigin, fees[1].submissionOrigin)
        assertNull(fees[2].submissionOrigin)
        assertNull(fees[3].submissionOrigin)
    }

    @Test
    fun `submission only has no invented post submission fees or commission`() {
        val submission = SubstrateFee(amount = BigInteger.ZERO, submissionOrigin = origin, asset = asset)
        whenever(operationFee.submissionFee).thenReturn(SubmissionFeeWithLabel(fee = submission))
        whenever(operationFee.postSubmissionFees).thenReturn(AtomicSwapOperationFee.PostSubmissionFees())

        val fee = operationFee.historyFees(segmentIndex = 0).single()

        assertEquals(CreateSwapHistoryEntryParams.Fee.Kind.SUBMISSION, fee.kind)
        assertEquals(BigInteger.ZERO, fee.amountInPlanks)
        assertEquals(origin, fee.submissionOrigin)
    }
}
