package io.novafoundation.nova.feature_swap_impl.data.fees

import android.util.Log
import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.core_db.model.SwapExchangeTypeLocal
import io.novafoundation.nova.core_db.model.SwapFeeLocal
import io.novafoundation.nova.core_db.model.SwapRouteEdgeLocal
import io.novafoundation.nova.core_db.model.SwapStepExecutionLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.feature_swap_impl.data.SwapTransactionBlockSource
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.WalletRepository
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

    private val walletRepository = mock(WalletRepository::class.java)

    private val source = SwapPaidFeeSource(
        chainRegistry = chainRegistry,
        blockSource = blockSource,
        eventsRepository = eventsRepository,
        submissionFeeBinding = submissionFeeBinding,
        crossChainFeeSource = crossChainFeeSource,
        walletRepository = walletRepository,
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
    fun `ERC20 deposit pays the native gas fee for our signed hash including on revert`() = runTest {
        val tokenStep = evmDeposit(token = true)
        val nativeFee = evmFee()
        val tokenFee = nativeFee.copy(asset = tokenStep.route.single().assetIn)
        val estimates = listOf(nativeFee, tokenFee.copy(kind = SwapFeeLocal.Kind.PAID_FROM_AMOUNT))
        val included = EvmTransferOutcome.Included(successful = true, fee = BigInteger.TEN, blockHash = "block", blockNumber = BigInteger.ONE)
        whenever(walletRepository.resolvedEvmSubmission("origin", "signed")).thenReturn(included, included.copy(successful = false))

        repeat(2) {
            assertEquals(listOf(nativeFee.paid("10")), source.paidFees(tokenStep, estimates, order))
        }
        assertTrue(source.paidFees(tokenStep, listOf(tokenFee), order).isEmpty())
        assertTrue(source.paidFees(tokenStep, listOf(nativeFee.copy(signingAccount = signer.toHexString())), order).isEmpty())
        verifyNoInteractions(blockSource, eventsRepository, submissionFeeBinding, crossChainFeeSource)
    }

    @Test
    fun `native deposit can settle after the provider when the tracker catches up`() = runTest {
        val nativeStep = evmDeposit(token = false)
        val nativeFee = evmFee()
        val included = EvmTransferOutcome.Included(successful = true, fee = BigInteger.TEN, blockHash = "block", blockNumber = BigInteger.ONE)
        whenever(walletRepository.resolvedEvmSubmission("origin", "signed")).thenReturn(null, included)

        assertEquals(listOf(nativeFee.paid("10")), source.paidFees(nativeStep, listOf(nativeFee), order))
        verify(walletRepository, times(2)).resolvedEvmSubmission("origin", "signed")
        verifyNoInteractions(blockSource, eventsRepository)
    }

    @Test
    fun `missing unresolved dropped or incomplete EVM receipts keep the estimate`() = runTest {
        val nativeStep = evmDeposit(token = false)
        val estimates = listOf(evmFee())
        val incomplete = EvmTransferOutcome.Included(successful = true, fee = null, blockHash = "block", blockNumber = null)
        whenever(walletRepository.resolvedEvmSubmission("origin", "signed")).thenReturn(
            null,
            null,
            null,
            EvmTransferOutcome.Dropped(BigInteger.ONE),
            incomplete,
            incomplete.copy(fee = BigInteger.ONE, blockHash = null)
        )

        repeat(4) { assertTrue(source.paidFees(nativeStep, estimates, order).isEmpty()) }
        verify(walletRepository, times(6)).resolvedEvmSubmission("origin", "signed")
        verifyNoInteractions(blockSource, eventsRepository)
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

    private fun evmFee(): SwapFeeLocal {
        val accountId = ByteArray(20) { 1 }.toHexString()
        return fee.copy(signingAccount = accountId, executingAccount = accountId)
    }

    private fun evmDeposit(token: Boolean): SwapStepLocal {
        whenever(chain.isEthereumBased).thenReturn(true)
        whenever(asset.type).thenReturn(Chain.Asset.Type.EvmNative)
        val tokenAsset = mock(Chain.Asset::class.java)
        whenever(tokenAsset.chainId).thenReturn("origin")
        whenever(tokenAsset.id).thenReturn(1)
        whenever(tokenAsset.type).thenReturn(Chain.Asset.Type.EvmErc20(contractAddress = "0x" + "03".repeat(20)))
        whenever(chain.assetsById).thenReturn(mapOf(0 to asset, 1 to tokenAsset))
        val payAsset = if (token) tokenAsset.fullId else asset.fullId
        val address = "0x" + "01".repeat(20)
        whenever(order.payAsset).thenReturn(payAsset)
        whenever(order.signedHash).thenReturn("signed")
        whenever(order.depositTxHash).thenReturn("provider")
        whenever(order.signingAddress).thenReturn(address)
        whenever(order.refundAddress).thenReturn(address)
        val route = external.route.single().copy(assetIn = AssetAndChainId(chainId = payAsset.chainId, assetId = payAsset.assetId))
        return external.copy(route = listOf(route))
    }

    private fun SwapFeeLocal.paid(amount: String) = copy(payment = SwapFeeLocal.Payment(transactionHash = "signed", amountInPlanks = amount))
}
