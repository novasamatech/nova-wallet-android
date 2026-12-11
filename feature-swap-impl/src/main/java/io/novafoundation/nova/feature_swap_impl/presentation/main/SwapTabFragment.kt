package io.novafoundation.nova.feature_swap_impl.presentation.main

import android.os.Bundle
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapEntryPoint
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapSettingsPayload

class SwapTabFragment : BaseSwapFormFragment() {

    companion object {
        private const val PAYLOAD = "swap_tab_payload"

        private const val INITIAL_PAYLOAD = "swap_tab_initial_payload"

        fun getBundle(payload: SwapSettingsPayload?) = Bundle().apply { putParcelable(PAYLOAD, payload) }
    }

    override val display = SwapFormDisplay.TAB

    private var creationPayload: SwapSettingsPayload = SwapSettingsPayload.Restore

    /** Set when navigation passed a payload; the bottom bar opens the tab without one. */
    private var navigationEntryPoint: SwapEntryPoint? = null

    /** The ViewModel is injected with the first view; a fragment removed without one never reached it. */
    private var viewModelAttached = false

    override fun onCreate(savedInstanceState: Bundle?) {
        navigationEntryPoint = tabPayload()?.source
        if (savedInstanceState == null && tabPayload() == null) {
            arguments = getBundle(SwapSettingsPayload.Restore)
        }
        creationPayload = savedInstanceState?.getParcelable(INITIAL_PAYLOAD) ?: tabPayload() ?: SwapSettingsPayload.Restore
        super.onCreate(savedInstanceState)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // Only seeds a new ViewModel after process death; a retained ViewModel keeps the current form.
        outState.putParcelable(INITIAL_PAYLOAD, creationPayload)
        super.onSaveInstanceState(outState)
    }

    override fun initialPayload(): SwapSettingsPayload = creationPayload

    override fun initViews() {
        viewModelAttached = true
        tabPayload()?.let { payload ->
            arguments?.remove(PAYLOAD)
            navigationEntryPoint?.let(viewModel::onTabOpened)
            viewModel.applyTabPayload(payload)
        }
        viewModel.onTabShown()
        super.initViews()
    }

    override fun onDestroyView() {
        viewModel.onTabHidden()
        super.onDestroyView()
    }

    override fun onDestroy() {
        // The tab can also be switched while a screen covers it and the view is already gone.
        val leftForGood = viewModelAttached && !requireActivity().isChangingConfigurations
        if (leftForGood) {
            viewModel.onTabHidden()
        }
        super.onDestroy()
    }

    private fun tabPayload(): SwapSettingsPayload? = argumentOrNull(PAYLOAD)
}
