package io.novafoundation.nova.feature_swap_impl.presentation.route.list

import android.graphics.Paint
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import io.novafoundation.nova.common.list.SingleItemAdapter
import io.novafoundation.nova.common.utils.inflater
import io.novafoundation.nova.feature_swap_impl.databinding.ItemRouteTermsBinding

class SwapRouteTermsAdapter(
    private val onTermsClicked: () -> Unit,
) : SingleItemAdapter<SwapRouteTermsAdapter.Holder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        return Holder(ItemRouteTermsBinding.inflate(parent.inflater(), parent, false))
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(onTermsClicked)
    }

    class Holder(private val binder: ItemRouteTermsBinding) : RecyclerView.ViewHolder(binder.root) {

        fun bind(onTermsClicked: () -> Unit) {
            binder.routeTermsLink.paintFlags = binder.routeTermsLink.paintFlags or Paint.UNDERLINE_TEXT_FLAG
            binder.routeTermsLink.setOnClickListener { onTermsClicked() }
        }
    }
}
