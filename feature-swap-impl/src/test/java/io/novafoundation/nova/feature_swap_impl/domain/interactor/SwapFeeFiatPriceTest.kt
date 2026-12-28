package io.novafoundation.nova.feature_swap_impl.domain.interactor

import android.util.Log
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFeeBase
import io.novafoundation.nova.feature_currency_api.domain.model.Currency
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.FeeWithLabel
import io.novafoundation.nova.feature_swap_api.domain.model.SubmissionFeeWithLabel
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapMaxAdditionalAmountDeduction
import io.novafoundation.nova.feature_swap_api.domain.model.fee.AtomicSwapOperationFee
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapService
import io.novafoundation.nova.feature_swap_impl.data.network.blockhain.updaters.SwapUpdateSystemFactory
import io.novafoundation.nova.feature_swap_impl.domain.SwapInputReserve
import io.novafoundation.nova.feature_swap_impl.domain.swap.PriceImpactThresholds
import io.novafoundation.nova.feature_swap_impl.domain.validation.validations.CanReceiveAssetOutValidationFactory
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TokenRepository
import io.novafoundation.nova.feature_wallet_api.domain.model.CoinRateChange
import io.novafoundation.nova.feature_wallet_api.domain.model.FiatAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.Token
import io.novafoundation.nova.feature_wallet_api.domain.validation.context.AssetsValidationContext
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.whenever
import java.math.BigDecimal
import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verify

class SwapFeeFiatPriceTest {

    private val tokenRepository = mock(TokenRepository::class.java)

    private val swapService = mock(SwapService::class.java)

    private val swapUpdateSystemFactory = mock(SwapUpdateSystemFactory::class.java)

    private val swapInputReserve = mock(SwapInputReserve::class.java)

    private val assetsValidationContextFactory = mock(AssetsValidationContext.Factory::class.java)

    private val canReceiveAssetOutValidationFactory = mock(CanReceiveAssetOutValidationFactory::class.java)

    private val priceImpactThresholds = mock(PriceImpactThresholds::class.java)

    private val interactor = SwapInteractor(
        priceImpactThresholds = priceImpactThresholds,
        swapService = swapService,
        tokenRepository = tokenRepository,
        swapUpdateSystemFactory = swapUpdateSystemFactory,
        swapInputReserve = swapInputReserve,
        assetsValidationContextFactory = assetsValidationContextFactory,
        canReceiveAssetOutValidationFactory = canReceiveAssetOutValidationFactory,
    )

    private val usd = currency(code = "USD", id = 0)

    private val eur = currency(code = "EUR", id = 1)

    private val originAsset = asset(chainId = "hydration", id = 0)

    private val depositAsset = asset(chainId = "polkadot", id = 0)

    private val origin = SubmissionOrigin(executingAccount = byteArrayOf(1), signingAccount = byteArrayOf(1))

    @Test
    fun `direct deposit prices its single network fee using the actual asset precision`() = runTest {
        val fee = fee(segment(asset = depositAsset, submission = 250))
        prepareTokens(token(asset = depositAsset, rate = "4"))

        assertPrice("10", usd, interactor.calculateFeePrices(fee).total)
        verify(tokenRepository).getTokens(listOf(depositAsset))
    }

    @Test
    fun `network fee totals price the expected EIP-1559 amount while the full cap is reserved`() = runTest {
        val gas = EvmFee(
            gasLimit = 10.toBigInteger(),
            gasPricing = GasPricing.Eip1559(maxPriorityFeePerGas = BigInteger.ONE, maxFeePerGas = 9.toBigInteger(), expectedFeePerGas = 5.toBigInteger()),
            submissionOrigin = origin,
            asset = depositAsset,
        )
        val segment = segment(asset = depositAsset, submission = 0)
        val labeled = SubmissionFeeWithLabel(gas)
        whenever(segment.fee.submissionFee).thenReturn(labeled)
        val fee = fee(segment)
        prepareTokens(token(asset = depositAsset, rate = "4"))

        assertPrice("2", usd, interactor.calculateFeePrices(fee).total)
        assertEquals(90.toBigInteger(), fee.totalFeeAmount(depositAsset))
    }

    @Test
    fun `mixed total includes account and holding fees and final deposit exactly once`() = runTest {
        val transfer = segment(asset = originAsset, submission = 200, accountAsset = depositAsset, paidByAccount = 30, paidFromAmount = 70)
        val deposit = segment(asset = depositAsset, submission = 50)
        val fee = fee(transfer, deposit, convertedIntermediate = 500)
        prepareTokens(token(asset = originAsset, rate = "2"), token(asset = depositAsset, rate = "4"))

        val prices = interactor.calculateFeePrices(fee)

        assertEquals(2, prices.segments.size)
        assertPrice("8", usd, prices.segments[0])
        assertPrice("2", usd, prices.segments[1])
        assertPrice("10", usd, prices.total)
    }

    @Test
    fun `a missing price leaves its segment and total unknown while keeping known segments`() = runTest {
        val fee = fee(segment(asset = originAsset, submission = 100), segment(asset = depositAsset, submission = 100))
        prepareTokens(token(asset = originAsset, rate = "2"), token(asset = depositAsset, rate = null))

        val prices = interactor.calculateFeePrices(fee)

        assertPrice("2", usd, prices.segments[0])
        assertNull(prices.segments[1])
        assertNull(prices.total)
    }

    @Test
    fun `missing token metadata cannot become a partial total`() = runTest {
        val fee = fee(segment(asset = originAsset, submission = 100), segment(asset = depositAsset, submission = 100))
        prepareTokens(token(asset = originAsset, rate = "2"))

        val prices = interactor.calculateFeePrices(fee)

        assertPrice("2", usd, prices.segments[0])
        assertNull(prices.segments[1])
        assertNull(prices.total)
    }

    @Test
    fun `empty token metadata keeps both a direct fee and total unknown`() = runTest {
        val fee = fee(segment(asset = depositAsset, submission = 100))
        prepareTokens()

        val prices = interactor.calculateFeePrices(fee)

        assertEquals(listOf<FiatAmount?>(null), prices.segments)
        assertNull(prices.total)
    }

    @Test
    fun `a fee component in another currency invalidates its segment and total`() = runTest {
        val fee = fee(segment(asset = originAsset, submission = 100, accountAsset = depositAsset, paidByAccount = 100))
        prepareTokens(token(asset = originAsset, rate = "2", currency = usd), token(asset = depositAsset, rate = "4", currency = eur))

        val prices = interactor.calculateFeePrices(fee)

        assertNull(prices.segments.single())
        assertNull(prices.total)
    }

    @Test
    fun `individually priced segments in different currencies cannot be summed`() = runTest {
        val fee = fee(segment(asset = originAsset, submission = 100), segment(asset = depositAsset, submission = 100))
        prepareTokens(token(asset = originAsset, rate = "2", currency = usd), token(asset = depositAsset, rate = "4", currency = eur))

        val prices = interactor.calculateFeePrices(fee)

        assertPrice("2", usd, prices.segments[0])
        assertPrice("4", eur, prices.segments[1])
        assertNull(prices.total)
    }

    @Test
    fun `a known zero network fee stays zero even when converted reserves and service fees are positive`() = runTest {
        val fee = fee(segment(asset = depositAsset, submission = 0), convertedIntermediate = 100)
        prepareTokens(token(asset = depositAsset, rate = "4"))

        val prices = interactor.calculateFeePrices(fee)

        assertPrice("0", usd, prices.segments.single())
        assertPrice("0", usd, prices.total)
    }

    @Test(expected = CancellationException::class)
    fun `cancelling a fee lookup never turns it into missing token prices`() = runTest {
        val fee = fee(segment(asset = depositAsset, submission = 100))
        whenever(tokenRepository.getTokens(any())).thenThrow(CancellationException("Cancelled fee lookup"))

        interactor.calculateFeePrices(fee)
    }

    @Test
    fun `restored network amounts use the same precision and mixed currency completeness rules`() = runTest {
        val fees = listOf(
            listOf(SubstrateFeeBase(amount = BigInteger.valueOf(200), asset = originAsset)),
            listOf(SubstrateFeeBase(amount = BigInteger.valueOf(50), asset = depositAsset)),
        )
        prepareTokens(token(asset = originAsset, rate = "2"), token(asset = depositAsset, rate = "4"))
        assertPrice("6", usd, interactor.calculateFeePrices(fees).total)

        prepareTokens(token(asset = originAsset, rate = "2"), token(asset = depositAsset, rate = null))
        assertNull(interactor.calculateFeePrices(fees).total)

        prepareTokens(token(asset = originAsset, rate = "2", currency = usd), token(asset = depositAsset, rate = "4", currency = eur))
        assertNull(interactor.calculateFeePrices(fees).total)
    }

    @Test
    fun `token lookup failure leaves restored network fees unknown`() = runTest {
        val fees = listOf(listOf(SubstrateFeeBase(amount = BigInteger.ONE, asset = depositAsset)))
        whenever(tokenRepository.getTokens(any())).thenThrow(IllegalStateException("Unavailable tokens"))

        mockStatic(Log::class.java).use {
            assertNull(interactor.calculateFeePrices(fees).total)
        }
    }

    @Test(expected = CancellationException::class)
    fun `restored fee lookup preserves cancellation`() = runTest {
        val fees = listOf(listOf(SubstrateFeeBase(amount = BigInteger.ONE, asset = depositAsset)))
        whenever(tokenRepository.getTokens(any())).thenThrow(CancellationException("Cancelled fee lookup"))

        interactor.calculateFeePrices(fees)
    }

    private suspend fun prepareTokens(vararg tokens: Token) {
        val tokensById = tokens.associateBy { it.configuration.fullId }
        whenever(tokenRepository.getTokens(any())).thenReturn(tokensById)
    }

    private fun token(asset: Chain.Asset, rate: String?, currency: Currency = usd) = Token(
        currency = currency,
        coinRate = rate?.let { CoinRateChange(recentRateChange = BigDecimal.ZERO, rate = it.toBigDecimal()) },
        configuration = asset,
    )

    private fun fee(vararg segments: SwapFee.SwapSegment, convertedIntermediate: Int = 0) = SwapFee(
        segments = segments.toList(),
        intermediateSegmentFeesInAssetIn = SubstrateFeeBase(
            amount = convertedIntermediate.toBigInteger(),
            asset = segments.first().fee.submissionFee.asset,
        ),
        additionalMaxAmountDeduction = SwapMaxAdditionalAmountDeduction(fromCountedTowardsEd = BigInteger.TEN),
        route = emptyList(),
    )

    private fun segment(
        asset: Chain.Asset,
        submission: Int,
        accountAsset: Chain.Asset = asset,
        paidByAccount: Int = 0,
        paidFromAmount: Int = 0,
    ): SwapFee.SwapSegment {
        val operationFee = mock(AtomicSwapOperationFee::class.java)
        val submissionFee = SubmissionFeeWithLabel(SubstrateFee(amount = submission.toBigInteger(), submissionOrigin = origin, asset = asset))
        val accountFees = if (paidByAccount == 0) {
            emptyList()
        } else {
            listOf(
                SubmissionFeeWithLabel(SubstrateFee(amount = paidByAccount.toBigInteger(), submissionOrigin = origin, asset = accountAsset))
            )
        }
        val holdingFees = if (paidFromAmount == 0) {
            emptyList()
        } else {
            listOf(
                FeeWithLabel(fee = SubstrateFeeBase(amount = paidFromAmount.toBigInteger(), asset = accountAsset), debugLabel = "Execution")
            )
        }
        val postSubmissionFees = AtomicSwapOperationFee.PostSubmissionFees(paidByAccount = accountFees, paidFromAmount = holdingFees)
        val serviceCommission = SubstrateFeeBase(amount = BigInteger.valueOf(99), asset = asset)
        whenever(operationFee.submissionFee).thenReturn(submissionFee)
        whenever(operationFee.postSubmissionFees).thenReturn(postSubmissionFees)
        whenever(operationFee.serviceCommission).thenReturn(serviceCommission)
        val operation = mock(AtomicSwapOperation::class.java)
        return SwapFee.SwapSegment(
            fee = operationFee,
            operation = operation,
            netFlow = SwapFee.SwapSegment.SegmentNetFlow(amountIn = BigInteger.TEN, amountOut = BigInteger.TEN, amountOutMin = BigInteger.ONE),
        )
    }

    private fun asset(chainId: String, id: Int): Chain.Asset {
        val asset = mock(Chain.Asset::class.java)
        whenever(asset.chainId).thenReturn(chainId)
        whenever(asset.id).thenReturn(id)
        whenever(asset.precision).thenReturn(2.asPrecision())
        return asset
    }

    private fun currency(code: String, id: Int) = Currency(
        code = code,
        name = code,
        symbol = code,
        category = Currency.Category.FIAT,
        popular = true,
        id = id,
        coingeckoId = code.lowercase(),
        selected = true,
    )

    private fun assertPrice(expected: String, currency: Currency, amount: FiatAmount?) {
        requireNotNull(amount)
        assertEquals(currency, amount.currency)
        assertEquals(0, expected.toBigDecimal().compareTo(amount.price))
    }
}
