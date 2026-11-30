package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.infrastructure.InfrastructureUrls
import io.novafoundation.nova.infrastructure.resolve
import com.google.gson.Gson
import com.google.gson.JsonParseException
import retrofit2.HttpException
import java.io.IOException

/**
 * Resolves the configured infrastructure origin for each request.
 * Transport errors and cancellation propagate to the caller.
 */
class ExchangerASource(
    private val api: ExchangerAApi,
    private val infrastructureUrls: InfrastructureUrls,
    private val gson: Gson
) {

    suspend fun assets(): List<ExchangerAAssetRemote> {
        val url = infrastructureUrls.resolve("/v1/exchanger-a/assets")
        val response = api.assets(url)
        val assets = response.assets ?: throw IOException("Missing Exchanger A assets")
        return assets.filterNotNull()
    }

    suspend fun quote(request: ExchangerAQuoteRequest): ExchangerAQuoteRemote {
        val url = infrastructureUrls.resolve("/v1/exchanger-a/quotes")
        return regionProtected { api.quote(url, request) }
    }

    suspend fun requireRegionAccess() {
        val url = infrastructureUrls.resolve("/v1/exchanger-a/region-check")
        when (regionProtected { api.regionCheck(url) }.available) {
            true -> Unit
            false -> throw SwapRegionUnavailableException()
            null -> throw IOException("Missing region availability")
        }
    }

    suspend fun createOrder(request: ExchangerAOrderRequest): ExchangerACreatedOrderRemote {
        val url = infrastructureUrls.resolve("/v1/exchanger-a/orders")
        val order = regionProtected { api.createOrder(url, request) }
        if (!ORDER_ID.matches(order.orderId.orEmpty()) || order.state.isNullOrBlank() || order.pollAfterSeconds < 0 ||
            order.depositAddress.isNullOrBlank() || order.payAmount.isNullOrBlank() || order.receiveAmount.isNullOrBlank() ||
            order.payoutAddress.isNullOrBlank() || order.refundAddress.isNullOrBlank()
        ) {
            throw IOException("Incomplete order creation response")
        }
        return order
    }

    suspend fun orderStatus(orderId: String): ExchangerAOrderStatusRemote {
        require(ORDER_ID.matches(orderId)) { "Invalid order ID" }
        val url = infrastructureUrls.resolve("/v1/exchanger-a/orders/$orderId")
        val status = api.orderStatus(url)
        val missingDetails = null in listOf<Any?>(status.payAmount, status.receiveAmount, status.refund)
        if (status.orderId != orderId || status.state.isNullOrBlank() || missingDetails) {
            throw IOException("Invalid order status response")
        }
        return status
    }

    private inline fun <T> regionProtected(request: () -> T): T {
        try {
            return request()
        } catch (error: HttpException) {
            if (error.code() != 451) throw error
            val code = try {
                error.response()?.errorBody()?.charStream()?.use { gson.fromJson(it, ExchangerAErrorEnvelope::class.java)?.error?.code }
            } catch (_: JsonParseException) {
                null
            }
            if (code == "region_unavailable") throw SwapRegionUnavailableException()
            throw error
        }
    }

    private companion object {
        val ORDER_ID = Regex("[a-z0-9]{14,24}")
    }
}
