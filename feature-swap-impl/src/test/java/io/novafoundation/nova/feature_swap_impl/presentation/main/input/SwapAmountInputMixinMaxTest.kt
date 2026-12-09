package io.novafoundation.nova.feature_swap_impl.presentation.main.input

import io.novafoundation.nova.common.presentation.AssetIconProvider
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.Precision
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.validation.FieldValidator
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_wallet_api.domain.model.Token
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.amountChooser.AmountChooserMixinBase
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.amountChooser.maxAction.MaxActionProvider
import io.novafoundation.nova.feature_wallet_api.presentation.mixin.amountChooser.maxAction.MaxAvailableBalance
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.whenever
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.math.BigInteger

private const val MAX_STATE_TIMEOUT_MILLIS = 5_000L

class SwapAmountInputMixinMaxTest {

    private val chainAsset = mock(Chain.Asset::class.java).also {
        whenever(it.precision).thenReturn(Precision(0))
        whenever(it.symbol).thenReturn(TokenSymbol("KSM"))
    }

    private val token = mock(Token::class.java).also {
        whenever(it.configuration).thenReturn(chainAsset)
    }

    private val tokenFlow = MutableStateFlow<Token?>(token)

    // Like the swap Max provider, it keeps the last balance when the side loses its token.
    private val maxActionProvider = object : MaxActionProvider {
        override val maxAvailableBalance = flowOf(MaxAvailableBalance.fromSingle(chainAsset, BigInteger.valueOf(28)))
    }

    private val fiatFormatter = object : AmountChooserMixinBase.FiatFormatter {
        override fun formatFlow(tokenFlow: Flow<Token>, amountFlow: Flow<BigDecimal>): Flow<CharSequence> = emptyFlow()
    }

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val factory = SwapAmountInputMixinFactory(
        mock(ChainRegistry::class.java),
        mock(ResourceManager::class.java),
        mock(AssetIconProvider::class.java)
    )

    private val mixin = factory.create(
        coroutineScope = scope,
        tokenFlow = tokenFlow,
        emptyAssetTitle = R.string.swap_field_asset_from_title,
        maxActionProvider = maxActionProvider,
        fiatFormatter = fiatFormatter,
        fieldValidator = mock(FieldValidator::class.java)
    )

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `side with a token shows Max`() = runBlocking {
        assertNotNull(awaitMaxDisplay { it != null })
        assertNotNull(mixin.maxAction.maxClick.first())
    }

    @Test
    fun `side that lost its token shows no Max`() = runBlocking {
        awaitMaxDisplay { it != null }

        tokenFlow.value = null

        assertNull(awaitMaxDisplay { it == null })
        assertNull(mixin.maxAction.maxClick.first())
    }

    private suspend fun awaitMaxDisplay(predicate: (String?) -> Boolean): String? = withTimeout(MAX_STATE_TIMEOUT_MILLIS) {
        mixin.maxAction.display.first(predicate)
    }
}
