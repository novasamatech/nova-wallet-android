package io.novafoundation.nova.feature_swap_impl.presentation.common.fee

import io.novafoundation.nova.feature_currency_api.domain.model.Currency
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapInteractor
import io.novafoundation.nova.feature_swap_impl.domain.interactor.SwapFeePrices
import io.novafoundation.nova.feature_wallet_api.domain.model.FiatAmount
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.FiatFormatter
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.amount.model.FiatConfig
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee.formatter.FeeFormatter
import io.novafoundation.nova.test_shared.whenever
import java.math.BigDecimal
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.mock

class SwapFeeFormatterTest {

    private val swapInteractor = mock(SwapInteractor::class.java)

    private val fee = mock(SwapFee::class.java)

    private val currency = mock(Currency::class.java)

    private var formattedAmount: BigDecimal? = null

    private var formattedCurrency: Currency? = null

    private val fiatFormatter = object : FiatFormatter {
        override fun formatFiat(fiatAmount: BigDecimal, currency: Currency, config: FiatConfig): CharSequence {
            formattedAmount = fiatAmount
            formattedCurrency = currency
            return "localized fee"
        }
    }

    private val formatter = SwapFeeFormatter(swapInteractor = swapInteractor, fiatFormatter = fiatFormatter)

    @Test
    fun `total uses the selected currency and existing calculated fees`() = runTest {
        val total = BigDecimal("0.02")
        val amount = FiatAmount(currency = currency, price = total)

        assertEquals("localized fee", formatter.formatTotalFee(amount))
        assertEquals(total, formattedAmount)
        assertSame(currency, formattedCurrency)
    }

    @Test
    fun `unknown fiat stays unknown in the form and the fee sheet`() = runTest {
        val prices = SwapFeePrices(tokens = emptyMap(), segments = listOf(null))
        whenever(swapInteractor.calculateFeePrices(fee)).thenReturn(prices)

        assertEquals("—", formatter.formatTotalFee(null))
        val context = mock(FeeFormatter.Context::class.java)
        val display = formatter.formatFee(
            fee = fee,
            configuration = FeeFormatter.Configuration(showZeroFiat = true),
            context = context,
        )
        assertEquals("—", display.title)
        assertNull(display.subtitle)
        assertNull(formattedAmount)
    }

    @Test
    fun `a known zero fee is formatted as a real amount`() = runTest {
        val amount = FiatAmount(currency = currency, price = BigDecimal.ZERO)

        assertEquals("localized fee", formatter.formatTotalFee(amount))
        assertEquals(BigDecimal.ZERO, formattedAmount)
        assertSame(currency, formattedCurrency)
    }
}
