package io.novafoundation.nova.feature_swap_impl.presentation.route

import io.novafoundation.nova.common.utils.FragmentPayloadCreator
import io.novafoundation.nova.common.utils.PayloadCreator
import io.novafoundation.nova.common.utils.payload
import io.novafoundation.nova.common.mixin.impl.observeBrowserEvents
import io.novafoundation.nova.feature_swap_impl.presentation.route.list.SwapRouteTermsAdapter
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapOperationPayload
import io.novafoundation.nova.common.mixin.impl.observeRetries
import androidx.recyclerview.widget.ConcatAdapter
import io.novafoundation.nova.common.base.BaseBottomSheetFragment
import io.novafoundation.nova.common.di.FeatureUtils
import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.domain.dataOrNull
import io.novafoundation.nova.common.domain.isLoading
import io.novafoundation.nova.common.utils.setVisible
import io.novafoundation.nova.common.view.dialog.errorDialog
import io.novafoundation.nova.feature_swap_api.di.SwapFeatureApi
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.databinding.FragmentRouteBinding
import io.novafoundation.nova.feature_swap_impl.di.SwapFeatureComponent
import io.novafoundation.nova.feature_swap_impl.presentation.route.list.SwapRouteAdapter
import io.novafoundation.nova.feature_swap_impl.presentation.route.list.SwapRouteViewHolder
import io.novafoundation.nova.feature_swap_impl.presentation.route.list.TimelineItemDecoration

class SwapRouteFragment : BaseBottomSheetFragment<SwapRouteViewModel, FragmentRouteBinding>() {

    companion object : PayloadCreator<SwapOperationPayload> by FragmentPayloadCreator()

    private lateinit var routeAdapter: SwapRouteAdapter

    private lateinit var termsAdapter: SwapRouteTermsAdapter

    override fun createBinding() = FragmentRouteBinding.inflate(layoutInflater)

    override fun initViews() {
        binder.swapRouteContent.itemAnimator = null

        val timelineDecoration = TimelineItemDecoration(
            context = requireContext(),
            shouldDecorate = { it is SwapRouteViewHolder }
        )
        binder.swapRouteContent.addItemDecoration(timelineDecoration)

        routeAdapter = SwapRouteAdapter()
        termsAdapter = SwapRouteTermsAdapter(viewModel::termsClicked)

        binder.swapRouteContent.adapter = ConcatAdapter(routeAdapter, termsAdapter)
    }

    override fun inject() {
        FeatureUtils.getFeature<SwapFeatureComponent>(
            requireContext(),
            SwapFeatureApi::class.java
        )
            .swapRoute()
            .create(this, payload())
            .inject(this)
    }

    override fun subscribe(viewModel: SwapRouteViewModel) {
        observeRetries(viewModel)
        observeBrowserEvents(viewModel)
        viewModel.showRouteDescription.observe { binder.swapRouteHeader.swapRouteDescription.setVisible(it) }
        viewModel.showProviderTerms.observe(termsAdapter::show)

        viewModel.swapRoute.observe { routeState ->
            binder.swapRouteProgress.setVisible(routeState.isLoading)
            routeAdapter.submitList(routeState.dataOrNull.orEmpty())

            if (routeState is ExtendedLoadingState.Error) {
                errorDialog(requireContext(), onConfirm = viewModel::backClicked) {
                    setMessage(R.string.common_undefined_error_message)
                    setOnCancelListener { viewModel.backClicked() }
                }
            }
        }
    }
}
