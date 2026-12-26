package io.novafoundation.nova.feature_swap_impl.data.exchanger

import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.infrastructure.crypto.AesGcmCipher
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString

class ExchangerAOrderKeyCipher(private val cipher: AesGcmCipher) {

    @Throws(IOException::class)
    suspend fun encrypt(orderId: String, orderKey: String): String = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            cipher.encrypt(orderKey.encodeToByteArray(), orderId.encodeToByteArray()).toByteString().base64()
        }.getOrElse { throw IOException("Could not protect the exchange order key", it) }
    }

    @Throws(IOException::class)
    suspend fun decrypt(orderId: String, encryptedOrderKey: String): String = withContext(Dispatchers.IO) {
        val bytes = encryptedOrderKey.decodeBase64() ?: throw IOException("Invalid encrypted exchange order key")
        runCatchingCancellable {
            cipher.decrypt(bytes.toByteArray(), orderId.encodeToByteArray()).decodeToString()
        }.getOrElse { throw IOException("Could not read the exchange order key", it) }
    }
}
