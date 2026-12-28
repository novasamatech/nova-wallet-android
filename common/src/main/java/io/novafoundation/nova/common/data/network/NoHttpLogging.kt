package io.novafoundation.nova.common.data.network

/** Excludes the complete Retrofit request and response from debug HTTP logs, including the URL. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class NoHttpLogging
