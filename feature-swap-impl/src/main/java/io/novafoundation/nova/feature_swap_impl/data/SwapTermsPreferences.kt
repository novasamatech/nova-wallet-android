package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.common.data.storage.Preferences
import javax.inject.Inject

class SwapTermsPreferences @Inject constructor(private val preferences: Preferences) {

    fun isAccepted(exchangeId: String): Boolean = preferences.getBoolean(acceptanceKey(exchangeId), defaultValue = false)

    fun markAccepted(exchangeId: String) = preferences.putBoolean(acceptanceKey(exchangeId), true)

    private fun acceptanceKey(exchangeId: String): String = "swap.terms.accepted.$exchangeId"
}
