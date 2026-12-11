package io.novafoundation.nova.feature_swap_impl.presentation.main

enum class SwapFormDisplay {

    TAB, STANDALONE;

    /** A tab form opens confirmation only while its tab is selected; a standalone form is its own screen. */
    fun canOpenConfirmation(isSwapsTabSelected: Boolean): Boolean {
        return this == STANDALONE || isSwapsTabSelected
    }
}
