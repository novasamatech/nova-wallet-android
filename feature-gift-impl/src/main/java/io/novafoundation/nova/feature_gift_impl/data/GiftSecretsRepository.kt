package io.novafoundation.nova.feature_gift_impl.data

import io.novafoundation.nova.common.data.storage.encrypt.EncryptedPreferences
import io.novasama.substrate_sdk_android.extensions.fromHex
import io.novasama.substrate_sdk_android.extensions.toHexString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val GIFT_SECRETS = "GIFT_SECRETS"

interface GiftSecretsRepository {

    suspend fun putGiftAccountSeed(accountId: ByteArray, seed: ByteArray)

    suspend fun getGiftAccountSeed(accountId: ByteArray): ByteArray?

    suspend fun removeGiftAccountSeed(accountId: ByteArray)
}

class RealGiftSecretsRepository(
    private val encryptedPreferences: EncryptedPreferences,
) : GiftSecretsRepository {

    override suspend fun putGiftAccountSeed(accountId: ByteArray, seed: ByteArray) = withContext(Dispatchers.IO) {
        val key = giftAccountKey(accountId)
        val encodedSeed = seed.toHexString()
        encryptedPreferences.putEncryptedStringAndCommit(key, encodedSeed)
        check(encryptedPreferences.getDecryptedString(key) == encodedSeed) { "Could not verify stored gift seed" }
    }

    override suspend fun getGiftAccountSeed(accountId: ByteArray): ByteArray? = withContext(Dispatchers.IO) {
        encryptedPreferences.getDecryptedString(giftAccountKey(accountId))?.fromHex()
    }

    override suspend fun removeGiftAccountSeed(accountId: ByteArray) = withContext(Dispatchers.IO) {
        encryptedPreferences.removeKey(giftAccountKey(accountId))
    }

    private fun giftAccountKey(accountId: ByteArray) = "${accountId.toHexString()}:$GIFT_SECRETS"
}
