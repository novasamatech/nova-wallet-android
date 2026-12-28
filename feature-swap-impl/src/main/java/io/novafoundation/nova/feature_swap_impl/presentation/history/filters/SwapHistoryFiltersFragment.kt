package io.novafoundation.nova.feature_swap_impl.presentation.history.filters

import com.google.android.material.switchmaterial.SwitchMaterial
import io.novafoundation.nova.common.base.BaseFragment
import io.novafoundation.nova.common.di.FeatureUtils
import io.novafoundation.nova.common.utils.FragmentPayloadCreator
import io.novafoundation.nova.common.utils.PayloadCreator
import io.novafoundation.nova.common.utils.payload
import io.novafoundation.nova.feature_swap_api.di.SwapFeatureApi
import io.novafoundation.nova.feature_swap_impl.databinding.FragmentSwapHistoryFiltersBinding
import io.novafoundation.nova.feature_swap_impl.di.SwapFeatureComponent
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFilters.Route
import io.novafoundation.nova.feature_swap_impl.presentation.history.SwapHistoryFilters.Status

class SwapHistoryFiltersFragment : BaseFragment<SwapHistoryFiltersViewModel, FragmentSwapHistoryFiltersBinding>() {

    companion object : PayloadCreator<SwapHistoryFiltersCommunicator.Request> by FragmentPayloadCreator()

    override fun createBinding() = FragmentSwapHistoryFiltersBinding.inflate(layoutInflater)

    override fun inject() {
        FeatureUtils.getFeature<SwapFeatureComponent>(requireContext(), SwapFeatureApi::class.java)
            .swapHistoryFilters()
            .create(this, payload())
            .inject(this)
    }

    override fun initViews() {
        binder.toolbar.setHomeButtonListener { viewModel.backClicked() }
        binder.toolbar.setRightActionClickListener { viewModel.resetClicked() }
        binder.apply.setOnClickListener { viewModel.applyClicked() }
        onBackPressed(viewModel::backClicked)
    }

    override fun subscribe(viewModel: SwapHistoryFiltersViewModel) {
        viewModel.state.observeAndResume { state ->
            binder.pending.bindToggle(state.pending) { viewModel.statusChanged(Status.PENDING, it) }
            binder.completed.bindToggle(state.completed) { viewModel.statusChanged(Status.COMPLETED, it) }
            binder.failedAndRefunded.bindToggle(state.failedAndRefunded) { viewModel.statusChanged(Status.FAILED_AND_REFUNDED, it) }
            binder.onChain.bindToggle(state.onChain) { viewModel.routeChanged(Route.ON_CHAIN, it) }
            binder.changeNow.bindToggle(state.changeNow) { viewModel.routeChanged(Route.CHANGE_NOW, it) }
            binder.toolbar.rightActionText.isEnabled = state.resetEnabled
        }
    }

    private fun SwitchMaterial.bindToggle(toggle: SwapHistoryFiltersViewModel.Toggle, onChanged: (Boolean) -> Unit) {
        setOnCheckedChangeListener(null)
        isChecked = toggle.checked
        isEnabled = toggle.enabled
        setOnCheckedChangeListener { _, checked -> onChanged(checked) }
    }
}
