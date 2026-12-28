package io.novafoundation.nova.common.data.network.rpc

import com.google.gson.Gson
import com.neovisionaries.ws.client.WebSocketFactory
import io.novasama.substrate_sdk_android.wsrpc.SocketService
import io.novasama.substrate_sdk_android.wsrpc.logging.Logger
import io.novasama.substrate_sdk_android.wsrpc.recovery.Reconnector
import io.novasama.substrate_sdk_android.wsrpc.request.RequestExecutor
import javax.inject.Inject
import javax.inject.Provider

class SocketServiceFactory @Inject constructor(
    private val gson: Gson,
    private val logger: Logger,
    val webSocketFactory: WebSocketFactory,
    private val reconnector: Provider<Reconnector>,
    private val requestExecutor: Provider<RequestExecutor>
) {

    fun create(factory: WebSocketFactory = webSocketFactory): SocketService {
        return SocketService(
            jsonMapper = gson,
            logger = logger,
            webSocketFactory = factory,
            reconnector = reconnector.get(),
            requestExecutor = requestExecutor.get()
        )
    }
}
