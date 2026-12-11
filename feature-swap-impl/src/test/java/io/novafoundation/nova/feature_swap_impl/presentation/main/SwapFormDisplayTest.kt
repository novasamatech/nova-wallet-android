package io.novafoundation.nova.feature_swap_impl.presentation.main

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwapFormDisplayTest {

    @Test
    fun `tab form opens confirmation while the swaps tab is selected`() {
        assertTrue(SwapFormDisplay.TAB.canOpenConfirmation(isSwapsTabSelected = true))
    }

    @Test
    fun `tab form does not open confirmation after another tab was selected`() {
        assertFalse(SwapFormDisplay.TAB.canOpenConfirmation(isSwapsTabSelected = false))
    }

    @Test
    fun `standalone form opens confirmation whatever tab is selected`() {
        assertTrue(SwapFormDisplay.STANDALONE.canOpenConfirmation(isSwapsTabSelected = true))
        assertTrue(SwapFormDisplay.STANDALONE.canOpenConfirmation(isSwapsTabSelected = false))
    }
}
