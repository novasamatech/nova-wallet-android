package io.novafoundation.nova.runtime.ethereum

/** The proxy did not accept a signed transaction, so the same bytes can go to a public node. */
internal class EvmProxyRefusal(val reason: Exception, private val mayBeForwarded: Boolean) : Exception(reason) {

    /** Once the proxy could have forwarded the bytes, a rejection by another node does not prove that they are lost. */
    fun outcomeAfter(directFailure: Exception): Exception {
        return if (mayBeForwarded && directFailure is EvmRpcException) reason else directFailure
    }
}
