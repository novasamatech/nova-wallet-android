package io.novafoundation.nova.feature_swap_impl.domain

import io.novafoundation.nova.common.utils.Precision
import io.novafoundation.nova.common.utils.emptyEthereumAddress
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentCurrency
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFee
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperationArgs
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSource
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.balances.AssetBalance
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransfer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransfers
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.whenever
import java.math.BigInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

class SwapDepositFeeEstimatorTest {

    @Test
    fun `ERC20 estimates a non-zero recipient before order creation and strictly checks the saved recipient on review`() = runBlocking {
        val registry = mock(ChainRegistry::class.java)
        val sources = mock(AssetSourceRegistry::class.java)
        val accounts = mock(AccountRepository::class.java)
        val estimator = SwapDepositFeeEstimator(registry, sources, accounts)
        val wallet = mock(MetaAccount::class.java)
        val chain = mock(Chain::class.java)
        val token = mock(Chain.Asset::class.java)
        val native = mock(Chain.Asset::class.java)
        val source = mock(AssetSource::class.java)
        val transfers = mock(AssetTransfers::class.java)
        val recipient = "0x" + "ab".repeat(20)
        val amount = 1_000_001.toBigInteger()
        val limit = SwapLimit.SpecifiedOut(amountOut = BigInteger.ONE, amountInQuote = amount, amountInMax = amount + BigInteger.TEN)
        val fee = EvmFee(
            gasLimit = 50_000.toBigInteger(),
            gasPricing = GasPricing.Eip1559.fromBaseFee(BigInteger.TEN, BigInteger.ONE),
            submissionOrigin = SubmissionOrigin.singleOrigin(ByteArray(20) { 7 }),
            asset = native,
        )
        whenever(registry.getChain("ethereum")).thenReturn(chain)
        whenever(chain.isEthereumBased).thenReturn(true)
        whenever(token.chainId).thenReturn("ethereum")
        whenever(token.type).thenReturn(Chain.Asset.Type.EvmErc20("0x" + "cd".repeat(20)))
        whenever(token.precision).thenReturn(Precision(6))
        whenever(accounts.getMetaAccount(7)).thenReturn(wallet)
        whenever(sources.sourceFor(token)).thenReturn(source)
        whenever(source.transfers).thenReturn(transfers)
        whenever(transfers.calculateFee(any(), any())).thenAnswer {
            val transfer = it.getArgument<AssetTransfer>(0)
            assertEquals(emptyEthereumAddress(), transfer.recipient)
            assertSame(wallet, transfer.sender)
            assertSame(token, transfer.originChainAsset)
            assertEquals(amount, transfer.amountPlanks)
            assertFalse(transfer.transferringMaxAmount)
            fee
        }
        val updated = fee.copy(gasLimit = 60_000.toBigInteger())
        whenever(transfers.calculateFeeForSubmission(any(), any())).thenAnswer {
            val transfer = it.getArgument<AssetTransfer>(0)
            assertEquals(recipient, transfer.recipient)
            assertSame(wallet, transfer.sender)
            assertEquals(amount, transfer.amountPlanks)
            updated
        }

        val beforeOrder = AtomicSwapOperationArgs(estimatedSwapLimit = limit, feePaymentCurrency = FeePaymentCurrency.Native, metaAccountId = 7)
        val unpaid = AtomicSwapOperationArgs(
            estimatedSwapLimit = limit,
            feePaymentCurrency = FeePaymentCurrency.Native,
            metaAccountId = 7,
            depositAddress = recipient,
        )
        assertSame(fee, estimator.estimateFee(token, beforeOrder).submissionFee.fee)
        val reviewed = estimator.estimateFee(token, unpaid)
        verify(transfers).calculateFee(any(), any())
        verify(transfers).calculateFeeForSubmission(any(), any())
        assertSame(updated, reviewed.submissionFee.fee)
    }

    @Test
    fun `estimates an exact transfer for the paying wallet and reserves ED only when required`() = runBlocking {
        val registry = mock(ChainRegistry::class.java)
        val sources = mock(AssetSourceRegistry::class.java)
        val accounts = mock(AccountRepository::class.java)
        val calculator = SwapDepositFeeEstimator(registry, sources, accounts)
        val sender = mock(MetaAccount::class.java)
        val pay = mock(Chain.Asset::class.java)
        val chain = mock(Chain::class.java)
        val source = mock(AssetSource::class.java)
        val transfers = mock(AssetTransfers::class.java)
        val balances = mock(AssetBalance::class.java)
        val origin = SubmissionOrigin.singleOrigin(byteArrayOf(42))
        val fee = SubstrateFee(BigInteger.TEN, origin, pay)
        val amount = 12345678.toBigInteger()
        `when`(pay.chainId).thenReturn("hub")
        `when`(pay.precision).thenReturn(Precision(6))
        `when`(registry.getChain("hub")).thenReturn(chain)
        `when`(sources.sourceFor(pay)).thenReturn(source)
        `when`(source.balance).thenReturn(balances)
        `when`(source.transfers).thenReturn(transfers)
        `when`(balances.existentialDeposit(pay)).thenReturn(123.toBigInteger())
        `when`(transfers.calculateFee(any(), any())).thenAnswer {
            val transfer = it.getArgument<AssetTransfer>(0)
            assertSame(sender, transfer.sender)
            assertSame(chain, transfer.originChain)
            assertSame(chain, transfer.destinationChain)
            assertSame(pay, transfer.destinationChainAsset)
            assertSame(FeePaymentCurrency.Native, transfer.feePaymentCurrency)
            assertEquals(amount, transfer.amountPlanks)
            assertFalse(transfer.transferringMaxAmount)
            fee
        }
        `when`(accounts.getMetaAccount(7)).thenReturn(sender)
        val args = AtomicSwapOperationArgs(SwapLimit.SpecifiedIn(amount, BigInteger.ONE, BigInteger.ONE), FeePaymentCurrency.Native, 7)
        assertSame(fee, calculator.estimateFee(pay, args).submissionFee.fee)
        `when`(transfers.totalCanDropBelowMinimumBalance(pay)).thenReturn(false, true)
        assertEquals(123.toBigInteger(), calculator.minimumBalance(pay).fromCountedTowardsEd)
        assertEquals(BigInteger.ZERO, calculator.minimumBalance(pay).fromCountedTowardsEd)
    }
}
