package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.common.data.network.OneShotRequest
import retrofit2.http.Headers
import okhttp3.HttpUrl
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Url

/** Exchanger A integration through the Nova backend. */
interface ExchangerAApi {

    @GET
    suspend fun assets(@Url url: HttpUrl): ExchangerAAssetsRemote

    @GET
    @Headers("Cache-Control: no-cache, no-store")
    suspend fun regionCheck(@Url url: HttpUrl): ExchangerARegionRemote

    @POST
    @OneShotRequest
    suspend fun createOrder(@Url url: HttpUrl, @Body request: ExchangerAOrderRequest): ExchangerACreatedOrderRemote

    @GET
    @Headers("Cache-Control: no-cache, no-store")
    suspend fun orderStatus(@Url url: HttpUrl): ExchangerAOrderStatusRemote

    @POST
    suspend fun quote(@Url url: HttpUrl, @Body request: ExchangerAQuoteRequest): ExchangerAQuoteRemote
}
