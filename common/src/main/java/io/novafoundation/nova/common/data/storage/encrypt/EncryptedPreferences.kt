package io.novafoundation.nova.common.data.storage.encrypt

interface EncryptedPreferences {

    fun putEncryptedString(field: String, value: String)

    fun putEncryptedStringAndCommit(field: String, value: String)

    fun getDecryptedString(field: String): String?

    fun hasKey(field: String): Boolean

    fun removeKey(field: String)
}
