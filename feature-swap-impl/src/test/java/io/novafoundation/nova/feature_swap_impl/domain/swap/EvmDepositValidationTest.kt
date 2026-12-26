package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.common.utils.Precision
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentCurrency
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFee
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSource
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransfers
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.domain.model.Asset
import io.novafoundation.nova.feature_wallet_api.domain.model.OriginFee
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.feature_wallet_api.domain.validation.context.AssetsValidationContext
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.test_shared.whenever
import java.math.BigInteger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

class EvmDepositValidationTest {

    private val chain = mock(Chain::class.java)

    private val native = mock(Chain.Asset::class.java)

    private val token = mock(Chain.Asset::class.java)

    private val wallet = mock(MetaAccount::class.java)

    private val assetSourceRegistry = mock(AssetSourceRegistry::class.java)

    private val source = mock(AssetSource::class.java)

    private val transfers = mock(AssetTransfers::class.java)

    private val assetsValidationContextFactory = mock(AssetsValidationContext.Factory::class.java)

    private val balances = mock(AssetsValidationContext::class.java)

    private val nativeBalance = mock(Asset::class.java)

    private val tokenBalance = mock(Asset::class.java)

    private val validation = EvmDepositValidation(
        assetSourceRegistry = assetSourceRegistry,
        assetsValidationContextFactory = assetsValidationContextFactory,
    )

    private val amount = 1_000_001.toBigInteger()

    private val reviewed = EvmFee(
        gasLimit = 50_000.toBigInteger(),
        gasPricing = pricing(base = 40, priority = 2),
        submissionOrigin = SubmissionOrigin.singleOrigin(ByteArray(20) { 7 }),
        asset = native,
    )

    @Before
    fun setUp() {
        whenever(chain.id).thenReturn("ethereum")
        whenever(chain.isEthereumBased).thenReturn(true)
        whenever(chain.assets).thenReturn(listOf(native, token))
        whenever(native.chainId).thenReturn("ethereum")
        whenever(native.id).thenReturn(0)
        whenever(native.precision).thenReturn(Precision(18))
        whenever(native.type).thenReturn(Chain.Asset.Type.EvmNative)
        whenever(token.chainId).thenReturn("ethereum")
        whenever(token.id).thenReturn(1)
        whenever(token.precision).thenReturn(Precision(6))
        whenever(token.type).thenReturn(Chain.Asset.Type.EvmErc20("0x" + "ab".repeat(20)))
        whenever(wallet.id).thenReturn(7L)
        whenever(assetSourceRegistry.sourceFor(native)).thenReturn(source)
        whenever(assetSourceRegistry.sourceFor(token)).thenReturn(source)
        whenever(source.transfers).thenReturn(transfers)
        whenever(assetsValidationContextFactory.create(7L)).thenReturn(balances)
    }

    @Test
    fun `native deposit requires principal plus the reviewed maximum fee in the signing wallet`() = runTest {
        val deposit = transfer(native)
        val total = amount + reviewed.amount
        val cheaperEstimate = reviewed.copy(gasPricing = pricing(base = 20, priority = 2))
        whenever(transfers.calculateFeeForSubmission(eq(deposit), any())).thenReturn(cheaperEstimate)
        whenever(balances.getAsset(native)).thenReturn(nativeBalance)
        suspend fun canSend(balance: BigInteger): Boolean {
            whenever(nativeBalance.transferableInPlanks).thenReturn(balance)
            return validation.canSubmit(deposit, reviewed)
        }

        assertFalse(canSend(BigInteger.ZERO))
        assertFalse(canSend(amount + reviewed.displayAmount))
        assertFalse(canSend(total - BigInteger.ONE))
        assertTrue(canSend(total))
        assertTrue(canSend(total + BigInteger.ONE))
        verify(balances, never()).getAsset(token)
    }

    @Test
    fun `ERC20 principal and maximum ETH fee must both be available independently`() = runTest {
        val deposit = transfer(token)
        val cheaperEstimate = reviewed.copy(gasLimit = reviewed.gasLimit - BigInteger.ONE)
        whenever(transfers.calculateFeeForSubmission(eq(deposit), any())).thenReturn(cheaperEstimate)
        whenever(balances.getAsset(native)).thenReturn(nativeBalance)
        whenever(balances.getAsset(token)).thenReturn(tokenBalance)
        suspend fun canSend(eth: BigInteger, tokens: BigInteger): Boolean {
            whenever(nativeBalance.transferableInPlanks).thenReturn(eth)
            whenever(tokenBalance.transferableInPlanks).thenReturn(tokens)
            return validation.canSubmit(deposit, reviewed)
        }

        assertFalse(canSend(eth = BigInteger.ZERO, tokens = amount))
        assertFalse(canSend(eth = reviewed.amount - BigInteger.ONE, tokens = amount + BigInteger.ONE))
        assertFalse(canSend(eth = reviewed.amount, tokens = BigInteger.ZERO))
        assertFalse(canSend(eth = reviewed.amount + BigInteger.ONE, tokens = amount - BigInteger.ONE))
        assertTrue(canSend(eth = reviewed.amount, tokens = amount))
        assertTrue(canSend(eth = reviewed.amount + BigInteger.ONE, tokens = amount + BigInteger.ONE))
    }

    @Test
    fun `strict estimate uses the exact deposit and wallet without falling back to an ordinary estimate`() = runTest {
        val deposit = transfer(token)
        val failure = IllegalStateException("Gas estimation failed")
        whenever(transfers.calculateFeeForSubmission(eq(deposit), any())).thenThrow(failure)

        val result = runCatching { validation.canSubmit(deposit, reviewed) }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertEquals(failure.message, result.exceptionOrNull()?.message)
        verify(assetSourceRegistry).sourceFor(token)
        verify(transfers).calculateFeeForSubmission(eq(deposit), any())
        verify(transfers, never()).calculateFee(any(), any())
        verifyNoInteractions(assetsValidationContextFactory)
    }

    @Test
    fun `legacy pricing accepts the approved gas price or less and rejects a change in pricing model`() = runTest {
        val legacy = reviewed.copy(gasPricing = GasPricing.Legacy(BigInteger.TEN))
        val deposit = transfer(native, legacy)
        whenever(balances.getAsset(native)).thenReturn(nativeBalance)
        whenever(nativeBalance.transferableInPlanks).thenReturn(amount + legacy.amount)
        whenever(transfers.calculateFeeForSubmission(eq(deposit), any())).thenReturn(
            legacy.copy(gasPricing = GasPricing.Legacy(9.toBigInteger())),
            legacy,
            legacy.copy(gasPricing = GasPricing.Legacy(11.toBigInteger())),
            reviewed,
        )

        assertTrue(validation.canSubmit(deposit, legacy))
        assertTrue(validation.canSubmit(deposit, legacy))
        assertFalse(validation.canSubmit(deposit, legacy))
        assertFalse(validation.canSubmit(deposit, legacy))
    }

    @Test
    fun `EIP1559 compares the new base fee plus the approved priority fee to the original cap`() = runTest {
        val deposit = transfer(native)
        whenever(balances.getAsset(native)).thenReturn(nativeBalance)
        whenever(nativeBalance.transferableInPlanks).thenReturn(amount + reviewed.amount)
        // Cap 82 and approved priority 2 permit a base fee up to 80 regardless of the newly suggested priority.
        whenever(transfers.calculateFeeForSubmission(eq(deposit), any())).thenReturn(
            reviewed.copy(gasPricing = pricing(base = 79, priority = 10)),
            reviewed.copy(gasPricing = pricing(base = 80, priority = 10)),
            reviewed.copy(gasPricing = pricing(base = 81, priority = 1)),
            reviewed.copy(gasPricing = GasPricing.Legacy(BigInteger.ONE)),
        )

        assertTrue(validation.canSubmit(deposit, reviewed))
        assertTrue(validation.canSubmit(deposit, reviewed))
        assertFalse(validation.canSubmit(deposit, reviewed))
        assertFalse(validation.canSubmit(deposit, reviewed))
    }

    @Test
    fun `gas must be positive and fit the approved gas limit even when the new unit price is lower`() = runTest {
        val deposit = transfer(native)
        whenever(balances.getAsset(native)).thenReturn(nativeBalance)
        whenever(nativeBalance.transferableInPlanks).thenReturn(amount + reviewed.amount)
        val estimate = reviewed.copy(gasPricing = pricing(base = 10, priority = 2))
        whenever(transfers.calculateFeeForSubmission(eq(deposit), any())).thenReturn(
            estimate.copy(gasLimit = BigInteger.ZERO),
            estimate.copy(gasLimit = reviewed.gasLimit - BigInteger.ONE),
            estimate,
            estimate.copy(gasLimit = reviewed.gasLimit + BigInteger.ONE),
        )

        assertFalse(validation.canSubmit(deposit, reviewed))
        assertTrue(validation.canSubmit(deposit, reviewed))
        assertTrue(validation.canSubmit(deposit, reviewed))
        assertFalse(validation.canSubmit(deposit, reviewed))
    }

    @Test
    fun `zero recipient and a non-native reviewed fee fail before gas estimation`() = runTest {
        val zero = transfer(token).copy(recipient = "0x" + "00".repeat(20))
        val wrongAsset = reviewed.copy(asset = token)
        assertFalse(validation.canSubmit(zero, reviewed))
        assertFalse(validation.canSubmit(transfer(token, wrongAsset), wrongAsset))
        verifyNoInteractions(transfers, assetsValidationContextFactory)
    }

    @Test
    fun `a different signer or fee asset and a non-EVM estimate each block the deposit`() = runTest {
        val deposit = transfer(token)
        val changedSigner = reviewed.submissionOrigin.copy(signingAccount = ByteArray(20) { 9 })
        whenever(transfers.calculateFeeForSubmission(eq(deposit), any())).thenReturn(
            reviewed.copy(submissionOrigin = changedSigner),
            reviewed.copy(asset = token),
            SubstrateFee(amount = reviewed.amount, submissionOrigin = reviewed.submissionOrigin, asset = native),
        )

        repeat(3) { assertFalse(validation.canSubmit(deposit, reviewed)) }
        verifyNoInteractions(assetsValidationContextFactory)
    }

    private fun transfer(asset: Chain.Asset, fee: EvmFee = reviewed) = WeightedAssetTransfer(
        sender = wallet,
        recipient = "0x" + "12".repeat(20),
        originChain = chain,
        originChainAsset = asset,
        destinationChain = chain,
        destinationChainAsset = asset,
        feePaymentCurrency = FeePaymentCurrency.Native,
        amount = asset.amountFromPlanks(amount),
        transferringMaxAmount = false,
        fee = OriginFee(submissionFee = fee, deliveryFee = null),
    )

    private fun pricing(base: Int, priority: Int) = GasPricing.Eip1559(
        maxPriorityFeePerGas = priority.toBigInteger(),
        maxFeePerGas = (2 * base + priority).toBigInteger(),
        expectedFeePerGas = (base + priority).toBigInteger(),
    )
}
