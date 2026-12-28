package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.common.data.storage.Preferences
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.test_shared.whenever
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock

class SwapTermsPreferencesTest {

    @Test
    fun `only the accepted provider is remembered on reopening`() {
        val values = mutableMapOf<String, Boolean>()
        val storage = mock(Preferences::class.java) { invocation ->
            when (invocation.method.name) {
                "getBoolean" -> values[invocation.getArgument<String>(0)] ?: invocation.getArgument<Boolean>(1)
                "putBoolean" -> {
                    values[invocation.getArgument(0)] = invocation.getArgument(1)
                    null
                }
                else -> RETURNS_DEFAULTS.answer(invocation)
            }
        }
        val terms = SwapTermsPreferences(storage)
        assertFalse(terms.isAccepted(SwapExchangeType.EXCHANGER_A))

        terms.markAccepted(SwapExchangeType.EXCHANGER_A)
        assertEquals(mapOf("swap.terms.accepted.exchanger-a" to true), values)

        val reopened = SwapTermsPreferences(storage)
        assertTrue(reopened.isAccepted(SwapExchangeType.EXCHANGER_A))
        assertFalse(reopened.isAccepted(SwapExchangeType.HYDRATION))
    }

    @Test
    fun `existing ChangeNOW acceptance remains readable after typing the exchange`() {
        val storage = mock(Preferences::class.java)
        whenever(storage.getBoolean("swap.terms.accepted.exchanger-a", false)).thenReturn(true)
        val terms = SwapTermsPreferences(storage)

        assertTrue(terms.isAccepted(SwapExchangeType.EXCHANGER_A))
    }
}
