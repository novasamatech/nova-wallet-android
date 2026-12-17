package io.novafoundation.nova.feature_gift_impl.data

import io.novafoundation.nova.common.data.storage.encrypt.EncryptedPreferences
import io.novasama.substrate_sdk_android.extensions.toHexString
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class GiftSecretsRepositoryTest {

    private val preferences = mock(EncryptedPreferences::class.java)

    private val repository = RealGiftSecretsRepository(preferences)

    private val accountId = byteArrayOf(1, 2)

    private val seed = byteArrayOf(3, 4)

    private val key = "${accountId.toHexString()}:GIFT_SECRETS"

    @Test
    fun `seed write succeeds when the same seed can be decrypted`() = runBlocking {
        `when`(preferences.getDecryptedString(key)).thenReturn(seed.toHexString())

        repository.putGiftAccountSeed(accountId, seed)

        verify(preferences).putEncryptedStringAndCommit(key, seed.toHexString())
        verify(preferences).getDecryptedString(key)
        assertArrayEquals(seed, repository.getGiftAccountSeed(accountId))
    }

    @Test
    fun `a successful commit with missing or different decrypted contents fails before funding`() = runBlocking {
        for (decrypted in listOf(null, "", byteArrayOf(9, 9).toHexString())) {
            `when`(preferences.getDecryptedString(key)).thenReturn(decrypted)

            val result = runCatching { repository.putGiftAccountSeed(accountId, seed) }

            assertTrue(result.exceptionOrNull() is IllegalStateException)
        }
    }
}
