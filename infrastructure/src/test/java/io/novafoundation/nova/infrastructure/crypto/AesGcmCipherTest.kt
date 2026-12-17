package io.novafoundation.nova.infrastructure.crypto

import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AesGcmCipherTest {

    private val secret = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private val key = object : AesEncryptionKey {
        override fun getOrCreate(): SecretKey = secret

        override fun existing(): SecretKey = secret
    }

    private val cipher = AesGcmCipher(key)

    private val plaintext = "synthetic-record".toByteArray()

    private val scope = "https://infra.test|client|1".toByteArray()

    @Test
    fun `opens the previous profile 3 nonce ciphertext and tag format`() {
        val legacy = Cipher.getInstance("AES/GCM/NoPadding")
        legacy.init(Cipher.ENCRYPT_MODE, secret)
        legacy.updateAAD(scope)
        val saved = legacy.iv + legacy.doFinal(plaintext)

        assertArrayEquals(plaintext, cipher.decrypt(saved, scope))
    }

    @Test
    fun `changing associated data invalidates the record`() {
        val encrypted = cipher.encrypt(plaintext, scope)
        val otherScope = "https://infra.test|client|2".toByteArray()
        val result = runCatching { cipher.decrypt(encrypted, otherScope) }

        assertTrue(result.exceptionOrNull() is AEADBadTagException)
    }

    @Test
    fun `decryption never creates a replacement key`() {
        val encrypted = cipher.encrypt(plaintext, scope)
        val missingKey = object : AesEncryptionKey {
            override fun getOrCreate(): SecretKey = error("Should not create a key")

            override fun existing(): SecretKey? = null
        }
        val reader = AesGcmCipher(missingKey)
        val result = runCatching { reader.decrypt(encrypted, scope) }

        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }
}
