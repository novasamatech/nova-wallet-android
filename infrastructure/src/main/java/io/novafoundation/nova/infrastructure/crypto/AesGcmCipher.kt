package io.novafoundation.nova.infrastructure.crypto

import java.io.IOException
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec

class AesGcmCipher(private val key: AesEncryptionKey) {

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val NONCE_BYTES = 12
        const val TAG_BYTES = 16
    }

    @Throws(GeneralSecurityException::class, IOException::class, IllegalArgumentException::class)
    fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key.getOrCreate())
        cipher.updateAAD(associatedData)
        require(cipher.iv.size == NONCE_BYTES) { "Invalid encryption nonce" }
        return cipher.iv + cipher.doFinal(plaintext)
    }

    @Throws(GeneralSecurityException::class, IOException::class, IllegalArgumentException::class)
    fun decrypt(encrypted: ByteArray, associatedData: ByteArray): ByteArray {
        require(encrypted.size >= NONCE_BYTES + TAG_BYTES) { "Invalid encrypted data" }
        val existingKey = requireNotNull(key.existing()) { "Encryption key unavailable" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, existingKey, GCMParameterSpec(TAG_BYTES * 8, encrypted.copyOfRange(0, NONCE_BYTES)))
        cipher.updateAAD(associatedData)
        return cipher.doFinal(encrypted, NONCE_BYTES, encrypted.size - NONCE_BYTES)
    }
}
