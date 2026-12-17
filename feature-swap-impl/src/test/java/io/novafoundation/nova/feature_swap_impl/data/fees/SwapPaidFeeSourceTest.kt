package io.novafoundation.nova.feature_swap_impl.data.fees

import android.util.Log
import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.core_db.model.SwapExchangeTypeLocal
import io.novafoundation.nova.core_db.model.SwapFeeLocal
import io.novafoundation.nova.core_db.model.SwapRouteEdgeLocal
import io.novafoundation.nova.core_db.model.SwapStepExecutionLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.feature_swap_impl.data.SwapTransactionBlockSource
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.EventsRepository
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.ExtrinsicWithEvents
import io.novafoundation.nova.test_shared.whenever
import io.novasama.substrate_sdk_android.extensions.toHexString
import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

class SwapPaidFeeSourceTest {

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val blockSource = mock(SwapTransactionBlockSource::class.java)

    private val eventsRepository = mock(EventsRepository::class.java)

    private val submissionFeeBinding = mock(SwapSubmissionFeeBinding::class.java)

    private val crossChainFeeSource = mock(SwapCrossChainFeeSource::class.java)

    private val source = SwapPaidFeeSource(
        chainRegistry = chainRegistry,
        blockSource = blockSource,
        eventsRepository = eventsRepository,
        submissionFeeBinding = submissionFeeBinding,
        crossChainFeeSource = crossChainFeeSource,
    )

    private val chain = mock(Chain::class.java)

    private val asset = mock(Chain.Asset::class.java)

    private val receipt = mock(ExtrinsicWithEvents::class.java)

    private val order = mock(ExternalSwapExecution::class.java)

    private val signer = ByteArray(32) { 1 }

    private val account = ByteArray(32) { 2 }

    private val fee = SwapFeeLocal(
        segmentIndex = 0,
        kind = SwapFeeLocal.Kind.SUBMISSION,
        asset = AssetAndChainId(chainId = "origin", assetId = 0),
        amountInPlanks = "99",
        signingAccount = signer.toHexString(),
        executingAccount = account.toHexString(),
    )

    private val edge = SwapRouteEdgeLocal(
        exchangeType = SwapExchangeTypeLocal.CROSS_CHAIN,
        assetIn = fee.asset,
        assetOut = AssetAndChainId(chainId = "destination", assetId = 1),
        poolId = null,
    )

    private val step = SwapStepLocal(
        swapId = "swap",
        id = "0",
        position = 0,
        type = SwapStepLocal.Type.ON_CHAIN,
        route = listOf(edge),
        execution = SwapStepExecutionLocal(
            sessionId = "session",
            confirmedFees = listOf(fee),
            chainId = "origin",
            createdAt = 1,
            state = SwapStepExecutionLocal.State.COMPLETED,
            amountInPlanks = "2000",
            estimatedAmountOutPlanks = "1000",
            limitInPlanks = "900",
            specifiedIn = true,
            signedHash = "signed",
            blockHash = "included",
            receivedAmountInPlanks = "1000",
            executingAccount = account.toHexString(),
            signingAccount = signer.toHexString(),
            executionType = SwapStepExecutionLocal.ExecutionType.IMMEDIATE,
        ),
    )

    private val external = step.copy(
        execution = null,
        type = SwapStepLocal.Type.EXCHANGER_A,
        route = listOf(edge.copy(exchangeType = SwapExchangeTypeLocal.EXCHANGER_A)),
    )

    @Before
    fun setUp() = runTest {
        whenever(chainRegistry.getChain("origin")).thenReturn(chain)
        whenever(chain.id).thenReturn("origin")
        whenever(chain.addressPrefix).thenReturn(42)
        whenever(asset.id).thenReturn(0)
        whenever(asset.chainId).thenReturn("origin")
        whenever(chain.assetsById).thenReturn(mapOf(0 to asset))
        whenever(receipt.extrinsicHash).thenReturn("signed")
        whenever(receipt.events).thenReturn(emptyList())
        whenever(eventsRepository.getExtrinsicWithEvents("origin", "signed", "canonical")).thenReturn(receipt)
        whenever(submissionFeeBinding.paidAmount(chain, asset, signer, emptyList())).thenReturn(BigInteger.TEN)
    }

    @Test
    fun `one canonical receipt settles independent components even when one event cannot be decoded`() = runTest {
        whenever(blockSource.findOrigin(chain, "signed", "included", account)).thenReturn("canonical")
        whenever(crossChainFeeSource.paidFromAmount(step, emptyList())).thenReturn(BigInteger.ZERO)
        whenever(crossChainFeeSource.paidByAccount(step, asset, emptyList())).thenThrow(IllegalArgumentException())
        val delivery = fee.copy(kind = SwapFeeLocal.Kind.PAID_BY_ACCOUNT)
        val execution = fee.copy(kind = SwapFeeLocal.Kind.PAID_FROM_AMOUNT)
        val estimates = listOf(fee, delivery, execution, fee.copy(segmentIndex = 1), fee.copy(kind = SwapFeeLocal.Kind.SERVICE_COMMISSION))

        val actual = mockStatic(Log::class.java).use { source.paidFees(step, estimates, null) }

        assertEquals(listOf(fee.paid("10"), execution.paid("0")), actual)
        verify(eventsRepository).getExtrinsicWithEvents("origin", "signed", "canonical")
    }

    @Test
    fun `same chain receipt can finalize after opening the unchanged completed record`() = runTest {
        val confirmed = step.copy(route = listOf(edge.copy(exchangeType = SwapExchangeTypeLocal.HYDRATION, assetOut = fee.asset)))
        whenever(blockSource.findOrigin(chain, "signed", "included", account)).thenReturn(null, "canonical")

        assertEquals(listOf(fee.paid("10")), source.paidFees(confirmed, listOf(fee), null))
        verify(blockSource, times(2)).findOrigin(chain, "signed", "included", account)
        verify(eventsRepository).getExtrinsicWithEvents("origin", "signed", "canonical")
    }

    @Test
    fun `a nonfinal block or an unrelated receipt cannot settle the fee`() = runTest {
        assertTrue(source.paidFees(step, listOf(fee), null).isEmpty())
        verifyNoInteractions(eventsRepository)
        verify(blockSource, times(3)).findOrigin(chain, "signed", "included", account)
        whenever(blockSource.findOrigin(chain, "signed", "included", account)).thenReturn("canonical")
        whenever(receipt.extrinsicHash).thenReturn("other")
        assertTrue(source.paidFees(step, listOf(fee), null).isEmpty())
        verifyNoInteractions(submissionFeeBinding)
    }

    @Test
    fun `deposit uses our signed hash and historical signer even if provider reports another hash`() = runTest {
        val payAsset = asset.fullId
        val signingAddress = chain.addressOf(signer)
        whenever(order.payAsset).thenReturn(payAsset)
        whenever(order.signedHash).thenReturn("signed")
        whenever(order.depositTxHash).thenReturn("provider")
        whenever(order.signingAddress).thenReturn(signingAddress)
        whenever(blockSource.findDeposit(chain, order, "signed")).thenReturn("canonical")

        assertEquals(listOf(fee.paid("10")), source.paidFees(external, listOf(fee), order))
        verify(eventsRepository).getExtrinsicWithEvents("origin", "signed", "canonical")
        verifyNoInteractions(crossChainFeeSource)
    }

    @Test
    fun `provider status without a signed transaction and simulation never produce paid fees`() = runTest {
        whenever(order.depositTxHash).thenReturn("provider")
        assertTrue(source.paidFees(external, listOf(fee), order).isEmpty())
        whenever(order.signedHash).thenReturn("signed")
        whenever(order.isSimulated).thenReturn(true)
        assertTrue(source.paidFees(external, listOf(fee), order).isEmpty())
        verifyNoInteractions(blockSource, eventsRepository)
    }

    @Test
    fun `cancellation while reading the payment cannot be swallowed as a missing fee`() = runTest {
        whenever(blockSource.findOrigin(chain, "signed", "included", account)).thenReturn("canonical")
        val cancellation = CancellationException()
        whenever(submissionFeeBinding.paidAmount(chain, asset, signer, emptyList())).thenThrow(cancellation)
        val failure = runCatching { source.paidFees(step, listOf(fee), null) }.exceptionOrNull()

        assertSame(cancellation, failure)
    }

    private fun SwapFeeLocal.paid(amount: String) = copy(payment = SwapFeeLocal.Payment(transactionHash = "signed", amountInPlanks = amount))
}
