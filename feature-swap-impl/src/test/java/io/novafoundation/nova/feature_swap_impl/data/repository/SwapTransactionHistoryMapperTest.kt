package io.novafoundation.nova.feature_swap_impl.data.repository

import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal
import io.novafoundation.nova.core_db.model.operation.SwapTypeLocal
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFee
import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novafoundation.nova.feature_account_api.data.signer.SubmissionHierarchy
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.SubmissionFeeWithLabel
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_api.domain.model.fee.AtomicSwapOperationFee
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.test_shared.whenever
import java.math.BigInteger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions

class SwapTransactionHistoryMapperTest {

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val accountRepository = mock(AccountRepository::class.java)

    private val mapper = SwapTransactionHistoryMapper(chainRegistry, accountRepository)

    private val origin = SubmissionOrigin.singleOrigin(ByteArray(32) { 1 })

    private val hierarchy = mock(SubmissionHierarchy::class.java)

    private val limit = SwapLimit.SpecifiedIn(BigInteger.TEN, BigInteger.valueOf(20), BigInteger.ONE)

    @Test
    fun `one transaction is represented once per affected asset with the same hash`() = runTest {
        val chain = mock(Chain::class.java)
        whenever(chain.addressPrefix).thenReturn(42)
        whenever(chainRegistry.getChain("chain")).thenReturn(chain)
        val feeAsset = mock(Chain.Asset::class.java)
        whenever(feeAsset.chainId).thenReturn("chain")
        whenever(feeAsset.id).thenReturn(0)
        val operation = mock(AtomicSwapOperation::class.java)
        whenever(operation.assetIn).thenReturn(FullChainAssetId("chain", 0))
        whenever(operation.assetOut).thenReturn(FullChainAssetId("chain", 1))
        val fee = mock(AtomicSwapOperationFee::class.java)
        whenever(fee.submissionFee).thenReturn(SubmissionFeeWithLabel(SubstrateFee(BigInteger.ONE, origin, feeAsset)))
        val segment = SwapFee.SwapSegment(fee, operation, SwapFee.SwapSegment.SegmentNetFlow(BigInteger.TEN, BigInteger.valueOf(19), BigInteger.ONE))
        val submission = ExtrinsicSubmission.Substrate(
            hash = "hash",
            submissionOrigin = origin,
            callExecutionType = CallExecutionType.IMMEDIATE,
            submissionHierarchy = hierarchy,
        )

        val pending = mapper.pendingOperations(7, segment, limit, submission)

        assertEquals(setOf(0, 1), pending.map { it.base.assetId.assetId }.toSet())
        assertTrue(pending.all { it.base.hash == "hash" && it.base.status == OperationBaseLocal.Status.PENDING })
        assertTrue(pending.all { it.base.source == OperationBaseLocal.Source.APP })
        assertEquals(BigInteger.valueOf(19), (pending.first().type as SwapTypeLocal).assetOut.amount)
    }

    @Test
    fun `delayed approval does not fabricate a pending executed swap`() = runTest {
        val segment = mock(SwapFee.SwapSegment::class.java)
        val submission = ExtrinsicSubmission.Substrate(
            hash = "approval",
            submissionOrigin = origin,
            callExecutionType = CallExecutionType.DELAYED,
            submissionHierarchy = hierarchy,
        )

        assertTrue(mapper.pendingOperations(7, segment, limit, submission).isEmpty())
        verifyNoInteractions(chainRegistry, accountRepository, segment)
    }
}
