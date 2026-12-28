package io.novafoundation.nova.common.data.network

import io.novafoundation.nova.common.data.storage.DebugSettings
import javax.inject.Inject
import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Invocation

class DebugHttpLoggingInterceptor internal constructor(
    private val settings: DebugSettings,
    logger: HttpLoggingInterceptor.Logger,
) : Interceptor {

    private val delegate = HttpLoggingInterceptor { message ->
        if (!settings.nodeLogsDisabled()) logger.log(message)
    }.setLevel(HttpLoggingInterceptor.Level.BODY)

    @Inject
    constructor(settings: DebugSettings) : this(settings = settings, logger = HttpLoggingInterceptor.Logger.DEFAULT)

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val method = request.tag(Invocation::class.java)?.method()
        if (settings.nodeLogsDisabled() || method?.isAnnotationPresent(NoHttpLogging::class.java) == true) {
            return chain.proceed(request)
        }

        return delegate.intercept(chain)
    }
}
