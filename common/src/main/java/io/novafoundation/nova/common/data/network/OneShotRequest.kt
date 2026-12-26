package io.novafoundation.nova.common.data.network

import java.lang.reflect.Type
import okhttp3.RequestBody
import okio.BufferedSink
import retrofit2.Converter
import retrofit2.Retrofit

/** The serialized body must not be sent again automatically after the first send attempt. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class OneShotRequest

internal object OneShotRequestConverterFactory : Converter.Factory() {

    override fun requestBodyConverter(
        type: Type,
        parameterAnnotations: Array<out Annotation>,
        methodAnnotations: Array<out Annotation>,
        retrofit: Retrofit
    ): Converter<*, RequestBody>? {
        if (methodAnnotations.none { it is OneShotRequest }) return null

        val converter = retrofit.nextRequestBodyConverter<Any>(this, type, parameterAnnotations, methodAnnotations)
        return Converter<Any, RequestBody> { value -> converter.convert(value)?.let(::OneShotBody) }
    }

    private class OneShotBody(private val delegate: RequestBody) : RequestBody() {
        override fun contentType() = delegate.contentType()
        override fun contentLength() = delegate.contentLength()
        override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)
        override fun isDuplex() = delegate.isDuplex()
        override fun isOneShot() = true
    }
}
