package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.infrastructure.InfrastructureUrls
import io.novafoundation.nova.infrastructure.resolve
import com.google.gson.Gson
import com.google.gson.JsonParseException
import io.novafoundation.nova.common.BuildConfig
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.isSimulatedOrderId
import okhttp3.HttpUrl
import retrofit2.HttpException
import java.io.IOException
import java.util.Locale

/**
 * Resolves the configured infrastructure origin for each request.
 * Transport errors and cancellation propagate to the caller.
 */
class ExchangerASource(
    private val api: ExchangerAApi,
    private val infrastructureUrls: InfrastructureUrls,
    private val gson: Gson,
    private val debug: Boolean = BuildConfig.DEBUG,
) {

    suspend fun assets(): List<ExchangerAAssetRemote> {
        val url = infrastructureUrls.resolve("/v1/exchanger-a/assets")
        val response = api.assets(url)
        val assets = response.assets ?: throw IOException("Missing Exchanger A assets")
        return assets.filterNotNull()
    }

    @Throws(IOException::class)
    suspend fun quote(
        request: ExchangerAQuoteRequest,
        simulation: ChangeNowSimulation = ChangeNowSimulation.DISABLED,
    ): ExchangerAQuoteRemote {
        val url = infrastructureUrls.resolve("/v1/exchanger-a/quotes")
        val header = simulationHeader(url, simulation)
        return regionProtected { api.quote(url, request, header) }
    }

    @Throws(IOException::class, SwapRegionUnavailableException::class)
    suspend fun requireRegionAccess() {
        val url = infrastructureUrls.resolve("/v1/exchanger-a/region-check")
        when (regionProtected { api.regionCheck(url) }.available) {
            true -> Unit
            false -> throw SwapRegionUnavailableException()
            null -> throw IOException("Missing region availability")
        }
    }

    @Throws(IOException::class, SwapRegionUnavailableException::class)
    suspend fun createOrder(
        request: ExchangerAOrderRequest,
        simulation: ChangeNowSimulation = ChangeNowSimulation.DISABLED,
    ): ExchangerACreatedOrderRemote {
        val url = infrastructureUrls.resolve("/v1/exchanger-a/orders")
        val header = simulationHeader(url, simulation)
        val order = regionProtected { api.createOrder(url, request, header) }
        if (order.orderId.isNullOrBlank()) throw IOException("Missing order ID in creation response")
        if (isSimulatedOrderId(order.orderId) != (simulation != ChangeNowSimulation.DISABLED)) {
            throw IOException("Exchange order does not match the requested simulation mode")
        }

        if (order.orderKey.isNullOrBlank() || !ORDER_KEY.matches(order.orderKey)) throw ExchangerAIncompleteOrder(orderId = order.orderId)
        if (!isValidExchangeOrderId(order.orderId) || order.state.isNullOrBlank() || order.pollAfterSeconds < 0 ||
            order.depositAddress.isNullOrBlank() || order.payAmount.isNullOrBlank() || order.receiveAmount.isNullOrBlank() ||
            order.payoutAddress.isNullOrBlank() || order.refundAddress.isNullOrBlank()
        ) {
            throw ExchangerAIncompleteOrder(orderId = order.orderId, orderKey = order.orderKey)
        }
        return order
    }

    @Throws(IOException::class, IllegalArgumentException::class)
    suspend fun orderStatus(
        orderId: String,
        orderKey: String,
        simulation: ChangeNowSimulation = ChangeNowSimulation.DISABLED,
    ): ExchangerAOrderStatusRemote {
        require(isValidExchangeOrderId(orderId)) { "Invalid order ID" }
        require(ORDER_KEY.matches(orderKey)) { "Invalid order key" }
        val url = infrastructureUrls.resolve("/v1/exchanger-a/orders/$orderId")
        // The backend routes a saved simulated ID to its simulator even without a scenario header.
        val header = if (isSimulatedOrderId(orderId)) {
            requireSimulationBackend(url)
            simulation.headerOrNull()
        } else {
            null
        }
        val status = api.orderStatus(url = url, orderKey = orderKey, simulation = header)
        val missingDetails = null in listOf<Any?>(status.payAmount, status.receiveAmount, status.refund)
        if (status.orderId != orderId || status.state.isNullOrBlank() || missingDetails) {
            throw IOException("Invalid order status response")
        }
        return status
    }

    @Throws(IOException::class)
    private fun simulationHeader(url: HttpUrl, simulation: ChangeNowSimulation): String? {
        if (simulation == ChangeNowSimulation.DISABLED) return null
        if (simulation == ChangeNowSimulation.UNSUPPORTED) throw IOException("Unsupported ChangeNOW simulation scenario")
        requireSimulationBackend(url)
        return simulation.headerOrNull()
    }

    private fun ChangeNowSimulation.headerOrNull(): String? {
        return when (this) {
            ChangeNowSimulation.DISABLED, ChangeNowSimulation.UNSUPPORTED -> null
            else -> name.lowercase(Locale.ROOT)
        }
    }

    @Throws(IOException::class)
    private fun requireSimulationBackend(url: HttpUrl) {
        val developmentOrigin = url.scheme == "https" && url.host == SIMULATION_HOST && url.port == 443 &&
            url.encodedUsername.isEmpty() && url.encodedPassword.isEmpty()
        if (!BuildConfig.DEBUG || !debug || !developmentOrigin) {
            throw IOException("ChangeNOW simulation requires a debug build and the development backend")
        }
    }

    private inline fun <T> regionProtected(request: () -> T): T {
        try {
            return request()
        } catch (error: HttpException) {
            if (error.code() == HTTP_UNAVAILABLE_FOR_LEGAL_REASONS && errorCode(error) == "region_unavailable") {
                throw SwapRegionUnavailableException()
            }
            throw error
        }
    }

    private fun errorCode(error: HttpException): String? = try {
        error.response()?.errorBody()?.charStream()?.use { gson.fromJson(it, ExchangerAErrorEnvelope::class.java)?.error?.code }
    } catch (_: JsonParseException) {
        null
    }

    private companion object {
        const val HTTP_UNAVAILABLE_FOR_LEGAL_REASONS = 451
        const val SIMULATION_HOST = "nova-infra-dev.novasama-tech.org"
        val ORDER_KEY = Regex("k[1-9][0-9]?_[A-Za-z0-9_-]{22}")
    }
}

private val ORDER_ID = Regex("[a-z0-9]{14,24}")

internal fun isValidExchangeOrderId(orderId: String): Boolean = ORDER_ID.matches(orderId)
