package io.novafoundation.nova.runtime.ethereum

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.novafoundation.nova.common.data.network.DebugHttpLoggingInterceptor
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.connection.NodeWithSaturatedUrl
import io.novafoundation.nova.runtime.multiNetwork.connection.UpdatableNodes
import io.novafoundation.nova.runtime.multiNetwork.connection.autobalance.strategy.NodeSelectionStrategyProvider
import io.novafoundation.nova.runtime.multiNetwork.connection.autobalance.strategy.NodeSequenceGenerator
import io.novafoundation.nova.runtime.multiNetwork.connection.autobalance.strategy.generateNodeIterator
import io.novasama.substrate_sdk_android.extensions.tryFindNonNull
import io.reactivex.Flowable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.web3j.protocol.ObjectMapperFactory
import org.web3j.protocol.Web3jService
import org.web3j.protocol.core.BatchRequest
import org.web3j.protocol.core.BatchResponse
import org.web3j.protocol.core.Request
import org.web3j.protocol.core.Response
import org.web3j.protocol.exceptions.ClientConnectionException
import org.web3j.protocol.http.HttpService
import org.web3j.protocol.websocket.events.Notification
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

internal const val SEND_RAW_TRANSACTION = "eth_sendRawTransaction"

private const val RETRY_DELAY_MILLIS = 1_000L

private val retryScheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
    Thread(runnable, "web3j-retry").apply { isDaemon = true }
}

class BalancingHttpWeb3jService(
    initialNodes: Chain.Nodes,
    private val httpClient: OkHttpClient,
    private val strategyProvider: NodeSelectionStrategyProvider,
    private val objectMapper: ObjectMapper = ObjectMapperFactory.getObjectMapper(),
    private val proxy: EvmRpcProxy? = null,
) : Web3jService, UpdatableNodes {

    private val nodeSwitcher = NodeSwitcher(
        initialStrategy = strategyProvider.createHttp(initialNodes),
    )

    // Losing the response to a write must not turn a later node's rejection into a definitive outcome.
    private val submissionClient = httpClient.newBuilder()
        .apply { interceptors().removeAll { it is DebugHttpLoggingInterceptor } }
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .build()

    private val proxyClient = proxy?.createClient(submissionClient)

    override fun updateNodes(nodes: Chain.Nodes) {
        val strategy = strategyProvider.createHttp(nodes)
        nodeSwitcher.updateNodes(strategy)
    }

    @Throws(IOException::class, ClientConnectionException::class, EvmRpcException::class)
    override fun <T : Response<*>> send(request: Request<*, out Response<*>>, responseType: Class<T>): T {
        val payload: String = objectMapper.writeValueAsString(request)

        if (request.method == SEND_RAW_TRANSACTION) {
            return submit(payload, responseType)
        }

        val result = makeRetryingRequest(
            payload
        ) { it.parseSingleResponse(responseType) }

        return result.throwOnRpcError()
    }

    @Throws(IOException::class)
    override fun <T : Response<*>> sendAsync(request: Request<*, out Response<*>>, responseType: Class<T>): CompletableFuture<T> {
        val payload: String = objectMapper.writeValueAsString(request)

        if (request.method == SEND_RAW_TRANSACTION) {
            val future = CallCancellableFuture<T>()
            enqueueSubmission(future, payload, responseType, currentNode(), refusal = null)
            return future
        }

        return enqueueRetryingRequest(
            payload = payload,
            retriableProcessResponse = { response -> response.parseSingleResponse(responseType) },
            nonRetriableProcessResponse = { it.throwOnRpcError() }
        )
    }

    @Throws(IOException::class)
    private fun currentNode(): NodeWithSaturatedUrl = nodeSwitcher.current() ?: throw IOException("No HTTP node available")

    @Throws(IOException::class, ClientConnectionException::class, EvmRpcException::class)
    private fun <T : Response<*>> submit(payload: String, responseType: Class<T>): T {
        val node = currentNode()
        val proxy = proxyClientFor(node)
        return try {
            submissionCall(payload, node, proxy ?: submissionClient).execute().parseSubmission(responseType, viaProxy = proxy != null)
        } catch (refusal: EvmProxyRefusal) {
            try {
                submissionCall(payload, node, submissionClient).execute().parseSubmission(responseType, viaProxy = false)
            } catch (failure: Exception) {
                throw refusal.outcomeAfter(failure)
            }
        }
    }

    private fun <T : Response<*>> enqueueSubmission(
        future: CallCancellableFuture<T>,
        payload: String,
        responseType: Class<T>,
        node: NodeWithSaturatedUrl,
        refusal: EvmProxyRefusal?,
    ) {
        val proxy = if (refusal == null) proxyClientFor(node) else null
        val call = submissionCall(payload, node, proxy ?: submissionClient)
        future.call = call
        if (future.isCancelled) return

        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = fail(e)

            override fun onResponse(call: Call, response: okhttp3.Response) {
                try {
                    future.complete(response.parseSubmission(responseType, viaProxy = proxy != null))
                } catch (refused: EvmProxyRefusal) {
                    if (!future.isCancelled) enqueueSubmission(future, payload, responseType, node, refused)
                } catch (failure: Exception) {
                    fail(failure)
                }
            }

            private fun fail(failure: Exception) {
                future.completeExceptionally(refusal?.outcomeAfter(failure) ?: failure)
            }
        })
    }

    @Throws(IOException::class, ClientConnectionException::class, EvmRpcException::class, EvmProxyRefusal::class)
    private fun <T : Response<*>> okhttp3.Response.parseSubmission(responseType: Class<T>, viaProxy: Boolean): T {
        val result = try {
            parseSingleResponse(responseType)
        } catch (failure: EvmHttpException) {
            // A rejected bearer never reaches a node. The authenticator has already dropped a token that was verified as invalid.
            if (viaProxy && failure.isUnauthorized) throw EvmProxyRefusal(failure, mayBeForwarded = false)
            if (viaProxy && failure.isRateLimited) throw EvmProxyRefusal(failure, mayBeForwarded = true)
            throw failure
        }
        val error = result.error
        if (viaProxy && error != null && isProxyUnavailable(error.code)) {
            throw EvmProxyRefusal(EvmRpcException(error.code, error.message), mayBeForwarded = true)
        }
        return result.throwOnRpcError()
    }

    private fun submissionCall(payload: String, node: NodeWithSaturatedUrl, client: OkHttpClient): Call {
        val body = object : RequestBody() {
            override fun contentType() = HttpService.JSON_MEDIA_TYPE

            override fun isOneShot() = true

            override fun writeTo(sink: okio.BufferedSink) {
                sink.writeUtf8(payload)
            }
        }

        val request = okhttp3.Request.Builder().url(node.saturatedUrl).post(body).build()
        return client.newCall(request)
    }

    @Throws(IOException::class, ClientConnectionException::class, EvmRpcException::class, IllegalArgumentException::class)
    override fun sendBatch(batchRequest: BatchRequest): BatchResponse {
        if (batchRequest.requests.isEmpty()) {
            return BatchResponse(emptyList(), emptyList())
        }

        require(batchRequest.requests.none { it.method == SEND_RAW_TRANSACTION }) { "Submit signed transactions individually" }
        val payload = objectMapper.writeValueAsString(batchRequest.requests)

        val result = makeRetryingRequest(
            payload
        ) { it.parseBatchResponse(batchRequest) }

        return result.throwOnRpcError()
    }

    @Throws(IOException::class, IllegalArgumentException::class)
    override fun sendBatchAsync(batchRequest: BatchRequest): CompletableFuture<BatchResponse> {
        if (batchRequest.requests.isEmpty()) return CompletableFuture.completedFuture(BatchResponse(emptyList(), emptyList()))

        require(batchRequest.requests.none { it.method == SEND_RAW_TRANSACTION }) { "Submit signed transactions individually" }
        val payload: String = objectMapper.writeValueAsString(batchRequest.requests)

        return enqueueRetryingRequest(
            payload = payload,
            retriableProcessResponse = { response -> response.parseBatchResponse(batchRequest) },
            nonRetriableProcessResponse = { it.throwOnRpcError() }
        )
    }

    override fun <T : Notification<*>?> subscribe(
        request: Request<*, out Response<*>>,
        unsubscribeMethod: String,
        responseType: Class<T>
    ): Flowable<T> {
        throw UnsupportedOperationException("Http transport does not support subscriptions")
    }

    override fun close() {
        // nothing to close
    }

    private fun proxyClientFor(node: NodeWithSaturatedUrl): OkHttpClient? {
        return proxyClient?.takeIf { !node.node.isCustom && proxy?.available == true }
    }

    private fun readAttempts(payload: String): Iterator<Call> = iterator {
        var node = nodeSwitcher.current() ?: return@iterator
        val client = proxyClientFor(node)
        if (client != null) yield(createHttpCall(payload, node.saturatedUrl, client))

        val attempted = mutableSetOf<String>()
        while (attempted.add(node.saturatedUrl)) {
            yield(createHttpCall(payload, node.saturatedUrl, httpClient))
            // The caller advances the iterator only after a failed read.
            node = nodeSwitcher.markCurrentNodeNotAccessible(node) ?: break
        }
    }

    @Throws(IOException::class, ClientConnectionException::class)
    private fun <T> makeRetryingRequest(payload: String, parse: (okhttp3.Response) -> T): T {
        val attempts = readAttempts(payload)
        for (call in attempts) {
            try {
                return call.execute().use(parse)
            } catch (failure: Exception) {
                if (!call.canRetry(failure) || !attempts.hasNext()) throw failure
            }
        }
        throw IOException("No HTTP node available")
    }

    private fun <T> enqueueRetryingRequest(
        payload: String,
        retriableProcessResponse: (okhttp3.Response) -> T,
        nonRetriableProcessResponse: (T) -> Unit
    ): CompletableFuture<T> {
        val completableFuture = CallCancellableFuture<T>()

        enqueueRetryingRequest(completableFuture, payload, retriableProcessResponse, nonRetriableProcessResponse)

        return completableFuture
    }

    private fun <T> enqueueRetryingRequest(
        future: CallCancellableFuture<T>,
        payload: String,
        retriableProcessResponse: (okhttp3.Response) -> T,
        nonRetriableProcessResponse: (T) -> Unit,
        attempts: Iterator<Call> = readAttempts(payload)
    ) {
        if (!attempts.hasNext()) {
            future.completeExceptionally(IOException("No HTTP node available"))
            return
        }
        val call = attempts.next()
        future.call = call
        if (future.isCancelled) return

        call.enqueue(object : Callback {

            override fun onFailure(call: Call, e: IOException) = retry(e)

            private fun retry(failure: Exception) {
                if (future.isCancelled) return
                if (!call.canRetry(failure)) {
                    future.completeExceptionally(failure)
                } else if (attempts.hasNext()) {
                    enqueueRetryingRequest(future, payload, retriableProcessResponse, nonRetriableProcessResponse, attempts)
                } else if (failure.isTemporary()) {
                    // Keep pending balance reads alive across a network outage or a rate limit.
                    scheduleRetry(future, payload, retriableProcessResponse, nonRetriableProcessResponse)
                } else {
                    future.completeExceptionally(failure)
                }
            }

            override fun onResponse(call: Call, response: okhttp3.Response) {
                try {
                    val parsedResponse = response.use {
                        if (future.isCancelled) return
                        retriableProcessResponse(it)
                    }

                    try {
                        nonRetriableProcessResponse(parsedResponse)

                        future.complete(parsedResponse)
                    } catch (e: Throwable) {
                        future.completeExceptionally(e)
                    }
                } catch (failure: Exception) {
                    retry(failure)
                }
            }
        })
    }

    private fun <T> scheduleRetry(
        future: CallCancellableFuture<T>,
        payload: String,
        retriableProcessResponse: (okhttp3.Response) -> T,
        nonRetriableProcessResponse: (T) -> Unit
    ) {
        retryScheduler.schedule(
            {
                if (!future.isCancelled) {
                    enqueueRetryingRequest(future, payload, retriableProcessResponse, nonRetriableProcessResponse)
                }
            },
            RETRY_DELAY_MILLIS,
            TimeUnit.MILLISECONDS
        )
    }

    private fun Exception.isTemporary(): Boolean = when (this) {
        is JsonProcessingException -> false
        is EvmHttpException -> isTemporary
        else -> this is IOException
    }

    private fun Call.canRetry(failure: Exception): Boolean {
        if (failure is CancellationException || isCanceled() || Thread.currentThread().isInterrupted) return false
        val cause = failure.cause
        val cancelled = failure is InterruptedIOException && cause is CancellationException && cause !is TimeoutCancellationException
        return !cancelled
    }

    private fun createHttpCall(request: String, url: String, client: OkHttpClient): Call {
        val mediaType = HttpService.JSON_MEDIA_TYPE
        val requestBody: RequestBody = request.toRequestBody(mediaType)

        val httpRequest: okhttp3.Request = okhttp3.Request.Builder()
            .url(url)
            .post(requestBody)
            .build()

        return client.newCall(httpRequest)
    }

    @Throws(EvmRpcException::class)
    private fun <T : Response<*>> T.throwOnRpcError(): T {
        val rpcError = error
        if (rpcError != null) {
            throw EvmRpcException(rpcError.code, rpcError.message)
        }

        return this
    }

    @Throws(EvmRpcException::class)
    private fun BatchResponse.throwOnRpcError(): BatchResponse {
        val rpcError = responses.tryFindNonNull { it.error }
        if (rpcError != null) {
            throw EvmRpcException(rpcError.code, rpcError.message)
        }

        return this
    }

    @Throws(IOException::class, ClientConnectionException::class)
    private fun <T : Response<*>> okhttp3.Response.parseSingleResponse(responseType: Class<T>): T = use {
        if (!isSuccessful) throw EvmHttpException(code)
        val bytes = body?.bytes() ?: throw ClientConnectionException("Missing RPC response")
        val result = objectMapper.readValue(bytes, responseType) ?: throw ClientConnectionException("Invalid RPC response")
        if (result.hasError()) request.tag(EvmRpcProxy::class.java)?.checkReadError(result.error.code)
        result
    }

    @Throws(IOException::class, ClientConnectionException::class)
    private fun okhttp3.Response.parseBatchResponse(origin: BatchRequest): BatchResponse {
        if (!isSuccessful) throw EvmHttpException(code)
        val bodyContent = body?.string() ?: throw ClientConnectionException("Missing RPC response")
        return BatchResponse(origin.requests, origin.parseResponse(bodyContent, request.tag(EvmRpcProxy::class.java)))
    }

    @Throws(IOException::class, ClientConnectionException::class)
    private fun BatchRequest.parseResponse(response: String, readProxy: EvmRpcProxy?): List<Response<*>> {
        val requestsById = requests.associateBy { it.id }
        val nodes = objectMapper.readTree(response) as ArrayNode

        return nodes.map { node ->
            val id = (node as ObjectNode).get("id").asLong()
            val request = requestsById.getValue(id)

            val result = objectMapper.treeToValue(node, request.responseType)
            if (result.hasError()) readProxy?.checkReadError(result.error.code)
            result
        }
    }
}

private class NodeSwitcher(
    initialStrategy: NodeSequenceGenerator,
) {

    private var nodeIterator = initialStrategy.generateNodeIterator()

    private var currentNode = nodeIterator.nextOrNull()

    @Synchronized
    fun updateNodes(strategy: NodeSequenceGenerator) {
        nodeIterator = strategy.generateNodeIterator()
        currentNode = nodeIterator.nextOrNull()
    }

    @Synchronized
    fun current(): NodeWithSaturatedUrl? = currentNode

    @Synchronized
    fun markCurrentNodeNotAccessible(node: NodeWithSaturatedUrl): NodeWithSaturatedUrl? {
        if (currentNode === node) currentNode = nodeIterator.nextOrNull()
        return currentNode
    }

    private fun Iterator<NodeWithSaturatedUrl>.nextOrNull() = if (hasNext()) next() else null
}

private class CallCancellableFuture<T> : CompletableFuture<T>() {

    @Volatile
    var call: Call? = null

    override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
        val cancelled = super.cancel(mayInterruptIfRunning)
        if (cancelled) call?.cancel()
        return cancelled
    }
}
