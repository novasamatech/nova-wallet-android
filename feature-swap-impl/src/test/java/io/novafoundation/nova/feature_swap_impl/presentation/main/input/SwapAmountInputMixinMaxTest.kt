package io.novafoundation.nova.feature_swap_impl.presentation.main.input

import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.common.utils.nullOnStart
import io.novafoundation.nova.common.validation.FieldValidator
import io.novafoundation.nova.feature_currency_api.domain.model.Currency
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_wallet_api.domain.model.Token
import io.novafoundation.nova.feature_wallet_api.presentation.formatters.formatPlanks
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.amountChooser.AmountChooserMixinBase
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.amountChooser.AmountChooserMixinBase.InputState
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.amountChooser.AmountChooserMixinBase.InputState.InputKind
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.amountChooser.invokeMaxClick
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.amountChooser.maxAction.MaxActionProvider
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.amountChooser.maxAction.MaxAvailableBalance
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.math.BigInteger
import kotlin.time.Duration.Companion.seconds

// The base Max action shares its flows on Dispatchers.Default, so a broken Max click fails by this timeout.
private val TEST_TIMEOUT = 10.seconds

class SwapAmountInputMixinMaxTest {

    private val chainRegistry = mock(ChainRegistry::class.java)
    private val resourceManager = mock(ResourceManager::class.java)
    private val assetIconProvider = mock(AssetIconProvider::class.java)
    private val fieldValidator = mock(FieldValidator::class.java)

    private val assetA = chainAsset(id = 0, symbol = "KSM")
    private val assetB = chainAsset(id = 1, symbol = "USDT")

    private val maxBalanceA = MaxAvailableBalance.fromSingle(assetA, BigInteger.valueOf(28))
    private val maxBalanceB = MaxAvailableBalance.fromSingle(assetB, BigInteger.valueOf(5))

    private val selectedToken = MutableStateFlow<Token?>(token(assetA))

    // Like the swap Max provider, it keeps the last balance until the next token's balance is loaded.
    private val providedMaxBalance = MutableStateFlow(maxBalanceA)

    private val maxActionProvider = object : MaxActionProvider {
        override val maxAvailableBalance = providedMaxBalance
    }

    private val fiatFormatter = object : AmountChooserMixinBase.FiatFormatter {
        override fun formatFlow(tokenFlow: Flow<Token>, amountFlow: Flow<BigDecimal>): Flow<CharSequence> = emptyFlow()
    }

    private val inputState = MutableStateFlow(InputState.empty())

    private val factory = SwapAmountInputMixinFactory(
        chainRegistry = chainRegistry,
        resourceManager = resourceManager,
        assetIconProvider = assetIconProvider
    )

    @Test
    fun `side with a token shows its Max`() = runTest(timeout = TEST_TIMEOUT) {
        val mixin = createMixin(backgroundScope)

        assertEquals(maxBalanceA.formatted(), mixin.maxAction.display.filterNotNull().first())
        assertNotNull(mixin.maxAction.maxClick.first())
    }

    @Test
    fun `Swap max from a dialog sets the max amount`() = runTest(timeout = TEST_TIMEOUT) {
        val mixin = createMixin(backgroundScope)
        mixin.maxAction.display.filterNotNull().first()

        mixin.invokeMaxClick()

        val expected = InputState(value = "28", initiatedByUser = true, inputKind = InputKind.MAX_ACTION)
        assertEquals(expected, inputState.first { it.inputKind == InputKind.MAX_ACTION })
    }

    @Test
    fun `side that lost its token shows no Max`() = runTest(timeout = TEST_TIMEOUT) {
        val mixin = createMixin(backgroundScope)
        mixin.maxAction.display.filterNotNull().first()

        selectedToken.value = null

        assertNull(mixin.maxAction.display.first { it == null })
        assertNull(mixin.maxAction.maxClick.first())
    }

    @Test
    fun `side whose token comes back shows Max again`() = runTest(timeout = TEST_TIMEOUT) {
        val mixin = createMixin(backgroundScope)
        mixin.maxAction.display.filterNotNull().first()
        selectedToken.value = null
        mixin.maxAction.display.first { it == null }

        selectedToken.value = token(assetA)

        assertEquals(maxBalanceA.formatted(), mixin.maxAction.display.filterNotNull().first())
        assertNotNull(mixin.maxAction.maxClick.first())
    }

    @Test
    fun `switched token never shows the previous token's Max`() = runTest(timeout = TEST_TIMEOUT) {
        val mixin = createMixin(backgroundScope)
        mixin.maxAction.display.filterNotNull().first()
        val displayedAfterSwitch = mutableListOf<String?>()

        selectedToken.value = token(assetB)
        mixin.maxAction.display.first { it == null }
        backgroundScope.launch { mixin.maxAction.display.toList(displayedAfterSwitch) }

        assertNull(mixin.maxAction.maxClick.first())

        providedMaxBalance.value = maxBalanceB

        assertEquals(maxBalanceB.formatted(), mixin.maxAction.display.filterNotNull().first())
        assertNotNull(mixin.maxAction.maxClick.first())
        assertFalse(maxBalanceA.formatted() in displayedAfterSwitch)
    }

    private fun createMixin(scope: CoroutineScope) = factory.create(
        coroutineScope = scope,
        tokenFlow = selectedToken.nullOnStart(),
        emptyAssetTitle = R.string.swap_field_asset_from_title,
        maxActionProvider = maxActionProvider,
        fiatFormatter = fiatFormatter,
        fieldValidator = fieldValidator,
        inputState = inputState
    )

    private fun MaxAvailableBalance.formatted() = displayedBalance.formatPlanks(chainAsset)

    private fun token(asset: Chain.Asset) = Token(
        currency = Currency("USD", "USD", "$", Currency.Category.FIAT, true, 0, "usd", true),
        coinRate = null,
        configuration = asset
    )

    private fun chainAsset(id: Int, symbol: String) = Chain.Asset(
        icon = null,
        id = id,
        priceId = null,
        chainId = "chain",
        symbol = TokenSymbol(symbol),
        precision = 0.asPrecision(),
        buyProviders = emptyMap(),
        sellProviders = emptyMap(),
        staking = emptyList(),
        type = Chain.Asset.Type.Native,
        source = Chain.Asset.Source.DEFAULT,
        name = symbol
    )
}
