package io.novafoundation.nova.runtime.ethereum

import android.util.Log
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.novafoundation.nova.common.utils.requireException
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.connection.NodeWithSaturatedUrl
import io.novafoundation.nova.runtime.multiNetwork.connection.UpdatableNodes
import io.novafoundation.nova.runtime.multiNetwork.connection.autobalance.strategy.NodeSelectionStrategyProvider
import io.novafoundation.nova.runtime.multiNetwork.connection.autobalance.strategy.NodeSequenceGenerator
import io.novafoundation.nova.runtime.multiNetwork.connection.autobalance.strategy.generateNodeIterator
import io.novasama.substrate_sdk_android.extensions.tryFindNonNull
import io.reactivex.Flowable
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
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

internal const val SEND_RAW_TRANSACTION = "eth_sendRawTransaction"

private const val RETRY_DELAY_MILLIS = 1_000L

private const val MISSING_RESULT_ERROR_CODE = 0

private val retryScheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
    Thread(runnable, "web3j-retry").apply { isDaemon = true }
}

/**
 * @param requireExplicitResult fail a single response that has no "result" field instead of reading it as an empty result.
 * Regular reads keep the lenient Web3j parsing, so nonce tracking behaves as before.
 */
class BalancingHttpWeb3jService(
    initialNodes: Chain.Nodes,
    private val httpClient: OkHttpClient,
    private val strategyProvider: NodeSelectionStrategyProvider,
    private val objectMapper: ObjectMapper = ObjectMapperFactory.getObjectMapper(),
    private val requireExplicitResult: Boolean = false,
) : Web3jService, UpdatableNodes {

    private val nodeSwitcher = NodeSwitcher(
        initialStrategy = strategyProvider.createHttp(initialNodes),
    )

    // Losing the response to a write must not turn a later node's rejection into a definitive outcome.
    private val submissionClient = httpClient.newBuilder()
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .build()

    override fun updateNodes(nodes: Chain.Nodes) {
        val strategy = strategyProvider.createHttp(nodes)
        nodeSwitcher.updateNodes(strategy)
    }

    override fun <T : Response<*>> send(request: Request<*, out Response<*>>, responseType: Class<T>): T {
        val payload: String = objectMapper.writeValueAsString(request)

        if (request.method == SEND_RAW_TRANSACTION) {
            return submissionCall(payload).execute().parseSingleResponse(responseType).throwOnRpcError()
        }

        val result = nodeSwitcher.makeRetryingRequest { url ->
            val call = createHttpCall(payload, url)

            call.execute().parseSingleResponse(responseType)
        }

        return result.throwOnRpcError()
    }

    override fun <T : Response<*>> sendAsync(request: Request<*, out Response<*>>, responseType: Class<T>): CompletableFuture<T> {
        val payload: String = objectMapper.writeValueAsString(request)

        if (request.method == SEND_RAW_TRANSACTION) {
            val future = CallCancellableFuture<T>()
            val call = submissionCall(payload)
            future.call = call
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    future.completeExceptionally(e)
                }

                override fun onResponse(call: Call, response: okhttp3.Response) {
                    runCatching { response.parseSingleResponse(responseType).throwOnRpcError() }
                        .fold(future::complete, future::completeExceptionally)
                }
            })
            return future
        }

        return enqueueRetryingRequest(
            payload = payload,
            retriableProcessResponse = { response -> response.parseSingleResponse(responseType) },
            nonRetriableProcessResponse = { it.throwOnRpcError() }
        )
    }

    private fun submissionCall(payload: String): Call {
        val url = nodeSwitcher.getCurrentNodeUrl() ?: throw IOException("No HTTP node available")
        val body = object : RequestBody() {
            override fun contentType() = HttpService.JSON_MEDIA_TYPE

            override fun isOneShot() = true

            override fun writeTo(sink: okio.BufferedSink) {
                sink.writeUtf8(payload)
            }
        }

        val request = okhttp3.Request.Builder().url(url).post(body).build()
        return submissionClient.newCall(request)
    }

    override fun sendBatch(batchRequest: BatchRequest): BatchResponse {
        if (batchRequest.requests.isEmpty()) {
            return BatchResponse(emptyList(), emptyList())
        }

        require(batchRequest.requests.none { it.method == SEND_RAW_TRANSACTION }) { "Submit signed transactions individually" }
        val payload = objectMapper.writeValueAsString(batchRequest.requests)

        val result = nodeSwitcher.makeRetryingRequest { url ->
            val call = createHttpCall(payload, url)

            call.execute().parseBatchResponse(batchRequest)
        }

        return result.throwOnRpcError()
    }

    override fun sendBatchAsync(batchRequest: BatchRequest): CompletableFuture<BatchResponse> {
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
        nonRetriableProcessResponse: (T) -> Unit
    ) {
        val url = nodeSwitcher.getCurrentNodeUrl() ?: return

        val call = createHttpCall(payload, url)
        future.call = call

        call.enqueue(object : Callback {

            override fun onFailure(call: Call, e: IOException) {
                if (future.isCancelled) return

                nodeSwitcher.markCurrentNodeNotAccessible()
                scheduleRetry(future, payload, retriableProcessResponse, nonRetriableProcessResponse)
            }

            override fun onResponse(call: Call, response: okhttp3.Response) {
                if (future.isCancelled) return

                try {
                    val parsedResponse = retriableProcessResponse(response)

                    try {
                        nonRetriableProcessResponse(parsedResponse)

                        future.complete(parsedResponse)
                    } catch (e: Throwable) {
                        future.completeExceptionally(e)
                    }
                } catch (_: Exception) {
                    nodeSwitcher.markCurrentNodeNotAccessible()
                    scheduleRetry(future, payload, retriableProcessResponse, nonRetriableProcessResponse)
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

    private fun createHttpCall(request: String, url: String): Call {
        val mediaType = HttpService.JSON_MEDIA_TYPE
        val requestBody: RequestBody = request.toRequestBody(mediaType)

        val httpRequest: okhttp3.Request = okhttp3.Request.Builder()
            .url(url)
            .post(requestBody)
            .build()

        return httpClient.newCall(httpRequest)
    }

    private fun <T : Response<*>> T.throwOnRpcError(): T {
        val rpcError = error
        if (rpcError != null) {
            throw EvmRpcException(rpcError.code, rpcError.message)
        }

        return this
    }

    private fun BatchResponse.throwOnRpcError(): BatchResponse {
        val rpcError = responses.tryFindNonNull { it.error }
        if (rpcError != null) {
            throw EvmRpcException(rpcError.code, rpcError.message)
        }

        return this
    }

    private fun <T : Response<*>> okhttp3.Response.parseSingleResponse(responseType: Class<T>): T {
        val parsedResponse = runCatching {
            body?.let {
                val content = it.bytes()
                val response = objectMapper.readValue(content, responseType)
                if (requireExplicitResult) response.failWithoutExplicitResult(content)

                response
            }
        }.getOrNull()

        if (!isSuccessful || parsedResponse == null) {
            throw ClientConnectionException("Invalid response received: $code; ${body?.string()}")
        }

        return parsedResponse
    }

    // Web3j parses any JSON object without a result, such as a gateway message, the same way as "result": null
    private fun Response<*>.failWithoutExplicitResult(content: ByteArray) {
        val hasExplicitResult = jsonrpc != null && objectMapper.readTree(content).has("result")
        if (hasError() || hasExplicitResult) return

        error = Response.Error(MISSING_RESULT_ERROR_CODE, "Response has no explicit result")
    }

    private fun okhttp3.Response.parseBatchResponse(origin: BatchRequest): BatchResponse {
        val bodyContent = body?.string()

        val parsedResponseResult = runCatching {
            origin.parseResponse(bodyContent!!)
        }

        val parsedResponses = parsedResponseResult.getOrNull()

        if (isSuccessful && parsedResponseResult.isFailure) {
            throw parsedResponseResult.requireException()
        }

        if (!isSuccessful) {
            throw ClientConnectionException("Invalid response received: $code; $bodyContent")
        }

        return BatchResponse(origin.requests, parsedResponses)
    }

    private fun BatchRequest.parseResponse(response: String): List<Response<*>> {
        val requestsById = requests.associateBy { it.id }
        val nodes = objectMapper.readTree(response) as ArrayNode

        return nodes.map { node ->
            val id = (node as ObjectNode).get("id").asLong()
            val request = requestsById.getValue(id)

            objectMapper.treeToValue(node, request.responseType)
        }
    }
}

private class NodeSwitcher(
    initialStrategy: NodeSequenceGenerator,
) {

    @Volatile
    private var balanceStrategy: NodeSequenceGenerator = initialStrategy

    @Volatile
    private var nodeIterator: Iterator<NodeWithSaturatedUrl>? = null

    @Volatile
    private var currentNodeUrl: String? = null

    init {
        updateNodes(initialStrategy)
    }

    @Synchronized
    fun updateNodes(strategy: NodeSequenceGenerator) {
        balanceStrategy = strategy

        nodeIterator = balanceStrategy.generateNodeIterator()
        selectNextNode()
    }

    @Synchronized
    fun getCurrentNodeUrl(): String? {
        return currentNodeUrl
    }

    @Suppress
    fun markCurrentNodeNotAccessible() {
        selectNextNode()
    }

    private fun selectNextNode() {
        val iterator = nodeIterator ?: return
        if (iterator.hasNext()) {
            currentNodeUrl = iterator.next().saturatedUrl
        }
    }
}

private fun <T> NodeSwitcher.makeRetryingRequest(request: (url: String) -> T): T {
    val url = getCurrentNodeUrl() ?: error("No url present to make a request")

    while (true) {
        try {
            return request(url)
        } catch (e: Throwable) {
            Log.w("Failed to execute request for url $url", e)

            markCurrentNodeNotAccessible()

            Thread.sleep(RETRY_DELAY_MILLIS)

            continue
        }
    }
}

private class CallCancellableFuture<T> : CompletableFuture<T>() {

    var call: Call? = null

    override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
        call?.cancel()

        return super.cancel(mayInterruptIfRunning)
    }
}
