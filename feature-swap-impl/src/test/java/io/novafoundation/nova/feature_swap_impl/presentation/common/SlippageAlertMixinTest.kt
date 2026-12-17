package io.novafoundation.nova.feature_swap_impl.presentation.common

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.Fraction.Companion.percents
import io.novafoundation.nova.feature_swap_api.domain.model.SlippageConfig
import io.novafoundation.nova.feature_swap_impl.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.anyInt
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

class SlippageAlertMixinTest {

    private val resources = mock(ResourceManager::class.java)
    private val config = SlippageConfig.default()
    private val slippage = MutableStateFlow(config.defaultSlippage)
    private val warnings = SlippageAlertMixinFactory(resources)
        .create(flowOf(config), slippage)
        .slippageAlertMessage

    @Test
    fun `low and high tolerance show their respective warnings`() = runTest {
        `when`(resources.getString(anyInt())).thenAnswer { it.arguments.first().toString() }

        slippage.value = 0.02.percents
        assertEquals(R.string.swap_low_tolerance_warning.toString(), warnings.first())

        slippage.value = 2.percents
        assertEquals(R.string.swap_high_tolerance_warning.toString(), warnings.first())
    }

    @Test
    fun `default tolerance and exact warning thresholds have no warning`() = runTest {
        for (tolerance in listOf(config.smallSlippage, config.defaultSlippage, config.bigSlippage)) {
            slippage.value = tolerance
            assertNull(warnings.first())
        }
        verifyNoInteractions(resources)
    }
}
