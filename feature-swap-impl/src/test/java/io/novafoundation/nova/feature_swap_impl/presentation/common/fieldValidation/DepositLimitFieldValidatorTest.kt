package io.novafoundation.nova.feature_swap_impl.presentation.common.fieldValidation

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.common.validation.FieldValidationResult
import io.novafoundation.nova.common.validation.getReasonOrNull
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.swap.QuoteProviderException.DepositLimit
import io.novafoundation.nova.feature_swap_impl.presentation.main.QuotingState
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class DepositLimitFieldValidatorTest {

    @Test
    fun `pay shows the quoted deposit limit even with empty pay input and clears it on requote`() = runBlocking {
        val registry = mock(ChainRegistry::class.java)
        val resources = mock(ResourceManager::class.java)
        val asset = mock(Chain.Asset::class.java)
        val chain = mock(Chain::class.java)
        `when`(asset.chainId).thenReturn("asset-hub")
        `when`(asset.precision).thenReturn(6.asPrecision())
        `when`(asset.symbol).thenReturn(TokenSymbol("USDT"))
        `when`(registry.getChain("asset-hub")).thenReturn(chain)
        `when`(chain.name).thenReturn("Asset Hub")
        `when`(resources.getString(R.string.swap_minimum_deposit_amount, "Asset Hub", "0.000001 USDT")).thenReturn("below minimum")
        `when`(resources.getString(R.string.swap_maximum_deposit_amount, "Asset Hub", "25 USDT")).thenReturn("above maximum")
        `when`(resources.getString(R.string.swap_deposit_above_limit, "Asset Hub")).thenReturn("unknown maximum")

        val state = MutableStateFlow<QuotingState>(QuotingState.Default)
        val validator = DepositLimitFieldValidator(resources, registry, state)
        val errors = validator.observe(emptyFlow())
        state.value = QuotingState.PayLimit(DepositLimit.BelowMinimum(asset, 1.toBigInteger()))
        assertEquals("below minimum", errors.first().getReasonOrNull())
        state.value = QuotingState.PayLimit(DepositLimit.AboveMaximum(asset, 25000000.toBigInteger()))
        assertEquals("above maximum", errors.first().getReasonOrNull())
        state.value = QuotingState.PayLimit(DepositLimit.AboveMaximum(asset, null))
        assertEquals("unknown maximum", errors.first().getReasonOrNull())
        state.value = QuotingState.Loading
        assertSame(FieldValidationResult.Ok, errors.first())
        state.value = mock(QuotingState.Loaded::class.java)
        assertSame(FieldValidationResult.Ok, errors.first())
    }
}
