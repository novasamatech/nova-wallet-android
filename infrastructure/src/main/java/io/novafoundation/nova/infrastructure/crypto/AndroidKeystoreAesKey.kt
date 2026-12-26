package io.novafoundation.nova.infrastructure.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class AndroidKeystoreAesKey(private val alias: String) : AesEncryptionKey {

    private companion object {
        const val PROVIDER = "AndroidKeyStore"

        // Two instances can use the same alias. A second generation would replace the first key.
        val creationLock = Any()
    }

    @Throws(GeneralSecurityException::class, IOException::class)
    override fun getOrCreate(): SecretKey = synchronized(creationLock) {
        existing() ?: createKey()
    }

    @Throws(GeneralSecurityException::class, IOException::class)
    override fun existing(): SecretKey? {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        return store.getKey(alias, null) as? SecretKey
    }

    @Throws(GeneralSecurityException::class)
    private fun createKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setUserAuthenticationRequired(false)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(spec)
            generateKey()
        }
    }
}
