package io.novafoundation.nova.infrastructure.crypto

import java.io.IOException
import java.security.GeneralSecurityException
import javax.crypto.SecretKey

interface AesEncryptionKey {

    @Throws(GeneralSecurityException::class, IOException::class)
    fun getOrCreate(): SecretKey

    @Throws(GeneralSecurityException::class, IOException::class)
    fun existing(): SecretKey?
}
