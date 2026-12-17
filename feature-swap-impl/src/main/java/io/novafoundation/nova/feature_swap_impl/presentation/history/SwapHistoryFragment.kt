package io.novafoundation.nova.feature_swap_impl.presentation.history

import androidx.recyclerview.widget.ConcatAdapter
import io.novafoundation.nova.common.base.BaseFragment
import io.novafoundation.nova.common.di.FeatureUtils
import io.novafoundation.nova.common.utils.letOrHide
import io.novafoundation.nova.common.domain.dataOrNull
import io.novafoundation.nova.common.domain.isLoading
import io.novafoundation.nova.common.list.CustomPlaceholderAdapter
import io.novafoundation.nova.common.mixin.impl.observeRetries
import io.novafoundation.nova.common.utils.setVisible
import io.novafoundation.nova.feature_swap_api.di.SwapFeatureApi
import io.novafoundation.nova.feature_swap_impl.R
import io.novafoundation.nova.feature_swap_impl.databinding.FragmentSwapHistoryBinding
import io.novafoundation.nova.feature_swap_impl.di.SwapFeatureComponent

class SwapHistoryFragment : BaseFragment<SwapHistoryViewModel, FragmentSwapHistoryBinding>(), SwapHistoryAdapter.Handler {

    private val historyAdapter = SwapHistoryAdapter(this)

    private val loadingAdapter = CustomPlaceholderAdapter(R.layout.item_swap_history_shimmering)

    override fun createBinding() = FragmentSwapHistoryBinding.inflate(layoutInflater)

    override fun inject() {
        FeatureUtils.getFeature<SwapFeatureComponent>(requireContext(), SwapFeatureApi::class.java)
            .swapHistory()
            .create(this)
            .inject(this)
    }

    override fun initViews() {
        binder.swapHistoryToolbar.setHomeButtonListener { viewModel.backClicked() }
        binder.swapHistoryFilters.setOnClickListener { viewModel.filtersClicked() }
        binder.swapHistoryList.itemAnimator = null
        binder.swapHistoryList.adapter = ConcatAdapter(loadingAdapter, historyAdapter)
    }

    override fun subscribe(viewModel: SwapHistoryViewModel) {
        observeRetries(viewModel)
        viewModel.isFiltered.observe { binder.swapHistoryFiltersDot.setVisible(it) }
        viewModel.history.observeAndResume { state ->
            val content = state.dataOrNull
            loadingAdapter.show(state.isLoading)
            historyAdapter.submitList(content?.items)
            binder.swapHistoryEmpty.letOrHide(content?.emptyMessage) { binder.swapHistoryEmpty.setText(it) }
        }
    }

    override fun onOperationClicked(item: SwapHistoryItemModel) {
        viewModel.operationClicked(item)
    }
}
