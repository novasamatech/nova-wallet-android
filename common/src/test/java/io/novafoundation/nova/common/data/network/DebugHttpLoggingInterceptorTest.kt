package io.novafoundation.nova.common.data.network

import io.novafoundation.nova.common.data.storage.DebugSettings
import io.novafoundation.nova.test_shared.whenever
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.logging.HttpLoggingInterceptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import retrofit2.Call
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path

class DebugHttpLoggingInterceptorTest {

    private val messages = mutableListOf<String>()

    private val requests = mutableListOf<Request>()

    private val settings = mock(DebugSettings::class.java)

    private val logger = HttpLoggingInterceptor.Logger { messages += it }

    private val timeHeaderInterceptor = TimeHeaderInterceptor()

    private val loggingInterceptor = DebugHttpLoggingInterceptor(settings = settings, logger = logger)

    private val backend = Interceptor { chain ->
        val request = chain.request()
        requests += request
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body("response body".toResponseBody())
            .build()
    }

    private val client = OkHttpClient.Builder()
        .addInterceptor(timeHeaderInterceptor)
        .addInterceptor(loggingInterceptor)
        .addInterceptor(backend)
        .build()

    private val networkApiCreator = NetworkApiCreator(okHttpClient = client, baseUrl = "https://example.test/")

    private val api = networkApiCreator.create(TestApi::class.java)

    @Test
    fun `sensitive requests reach the server without logging URLs headers or bodies`() {
        assertEquals("response body", api.create("private data").execute().body())
        assertEquals("response body", api.read("private-id", "private-key").execute().body())

        assertEquals(2, requests.size)
        assertEquals("/records/private-id", requests.last().url.encodedPath)
        assertEquals("private-key", requests.last().header("X-Secret"))
        assertTrue(messages.isEmpty())
    }

    @Test
    fun `ordinary requests still respect the debug logging setting`() {
        api.list().execute()
        assertTrue(messages.any { it.contains("response body") })

        messages.clear()
        whenever(settings.nodeLogsDisabled()).thenReturn(true)
        api.list().execute()
        assertTrue(messages.isEmpty())
    }

    private interface TestApi {

        @POST("records")
        @OneShotRequest
        @NoHttpLogging
        fun create(@Body body: String): Call<String>

        @GET("records/{id}")
        @NoHttpLogging
        fun read(@Path("id") id: String, @Header("X-Secret") key: String): Call<String>

        @GET("records")
        fun list(): Call<String>
    }
}
