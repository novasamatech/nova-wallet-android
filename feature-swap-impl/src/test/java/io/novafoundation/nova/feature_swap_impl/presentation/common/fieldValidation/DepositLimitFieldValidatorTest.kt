package io.novafoundation.nova.feature_swap_impl.presentation.common.fieldValidation

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.common.validation.FieldValidationResult
import io.novafoundation.nova.common.validation.getReasonOrNull
import io.novafoundation.nova.common.validation.isErrorWithTag
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.domain.swap.QuoteProviderException.DepositLimit
import io.novafoundation.nova.feature_swap_impl.presentation.main.QuotingState
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.whenever
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions

class DepositLimitFieldValidatorTest {

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val resourceManager = mock(ResourceManager::class.java) { call -> call.arguments.joinToString(" ") }

    private val asset = mock(Chain.Asset::class.java)

    private val chain = mock(Chain::class.java)

    private val state = MutableStateFlow<QuotingState>(QuotingState.Default)

    private val validator = DepositLimitFieldValidator(
        resourceManager = resourceManager,
        chainRegistry = chainRegistry,
        quotingState = state,
    )

    @Test
    fun `direct limits show swap amounts without a network lookup`() = runTest {
        prepareAsset()

        state.value = QuotingState.PayLimit(
            limit = DepositLimit.BelowMinimum(asset = asset, minimum = 1.toBigInteger()),
            isIntermediateDeposit = false,
        )
        assertError("${R.string.swap_minimum_swap_amount} 0.000001 USDT")

        state.value = QuotingState.PayLimit(
            limit = DepositLimit.AboveMaximum(asset = asset, maximum = 25000000000.toBigInteger()),
            isIntermediateDeposit = false,
        )
        assertError("${R.string.swap_maximum_swap_amount} 25,000 USDT")
        verifyNoInteractions(chainRegistry)
    }

    @Test
    fun `intermediate limits identify the deposit network and exact deposit amount`() = runTest {
        prepareAsset()
        whenever(chainRegistry.getChain("asset-hub")).thenReturn(chain)
        whenever(chain.name).thenReturn("Asset Hub")

        state.value = QuotingState.PayLimit(
            limit = DepositLimit.BelowMinimum(asset = asset, minimum = 1.toBigInteger()),
            isIntermediateDeposit = true,
        )
        assertError("${R.string.swap_minimum_deposit_amount} Asset Hub 0.000001 USDT")

        state.value = QuotingState.PayLimit(
            limit = DepositLimit.AboveMaximum(asset = asset, maximum = 25000000.toBigInteger()),
            isIntermediateDeposit = true,
        )
        assertError("${R.string.swap_maximum_deposit_amount} Asset Hub 25 USDT")
    }

    @Test
    fun `unknown maximum identifies the deposit asset and network in both route types`() = runTest {
        prepareAsset()
        whenever(chainRegistry.getChain("asset-hub")).thenReturn(chain)
        whenever(chain.name).thenReturn("Asset Hub")

        for (intermediate in listOf(false, true)) {
            state.value = QuotingState.PayLimit(
                limit = DepositLimit.AboveMaximum(asset = asset, maximum = null),
                isIntermediateDeposit = intermediate,
            )
            assertError("${R.string.swap_deposit_above_limit} Asset Hub USDT")
        }
    }

    @Test
    fun `large limits retain the final plank instead of rounding the amount`() = runTest {
        prepareAsset()
        state.value = QuotingState.PayLimit(
            limit = DepositLimit.BelowMinimum(asset = asset, minimum = "250000000001".toBigInteger()),
            isIntermediateDeposit = false,
        )

        assertError("${R.string.swap_minimum_swap_amount} 250,000.000001 USDT")
    }

    @Test
    fun `zero precision uses grouped integers without a decimal separator`() = runTest {
        prepareAsset()
        whenever(asset.precision).thenReturn(0.asPrecision())
        state.value = QuotingState.PayLimit(
            limit = DepositLimit.AboveMaximum(asset = asset, maximum = 25000.toBigInteger()),
            isIntermediateDeposit = false,
        )

        assertError("${R.string.swap_maximum_swap_amount} 25,000 USDT")
    }

    @Test
    fun `requote clears a limit error without requiring another pay field edit`() = runTest {
        prepareAsset()
        state.value = QuotingState.PayLimit(
            limit = DepositLimit.BelowMinimum(asset = asset, minimum = 1.toBigInteger()),
            isIntermediateDeposit = false,
        )
        assertError("${R.string.swap_minimum_swap_amount} 0.000001 USDT")

        for (quotingState in listOf(QuotingState.Loading, mock(QuotingState.Loaded::class.java), QuotingState.Error(IOException()), QuotingState.Default)) {
            state.value = quotingState
            assertSame(FieldValidationResult.Ok, validator.observe(emptyFlow()).first())
        }
    }

    private fun prepareAsset() {
        whenever(asset.chainId).thenReturn("asset-hub")
        whenever(asset.precision).thenReturn(6.asPrecision())
        whenever(asset.symbol).thenReturn(TokenSymbol("USDT"))
    }

    private suspend fun assertError(reason: String) {
        val error = validator.observe(emptyFlow()).first()
        assertEquals(reason, error.getReasonOrNull())
        assertTrue(error.isErrorWithTag(DepositLimitFieldValidator.ERROR_TAG))
    }
}
