package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.common.data.storage.Preferences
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
        assertFalse(terms.isAccepted("provider-a"))

        terms.markAccepted("provider-a")

        val reopened = SwapTermsPreferences(storage)
        assertTrue(reopened.isAccepted("provider-a"))
        assertFalse(reopened.isAccepted("provider-b"))
    }
}
