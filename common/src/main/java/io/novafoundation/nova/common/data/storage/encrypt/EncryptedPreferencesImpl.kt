package io.novafoundation.nova.common.data.storage.encrypt

import io.novafoundation.nova.common.data.storage.Preferences

class EncryptedPreferencesImpl(
    private val preferences: Preferences,
    private val encryptionUtil: EncryptionUtil
) : EncryptedPreferences {

    override fun putEncryptedString(field: String, value: String) {
        preferences.putString(field, encryptionUtil.encrypt(value))
    }

    override fun putEncryptedStringAndCommit(field: String, value: String) {
        val encrypted = encryptionUtil.encrypt(value)
        check(encrypted.isNotBlank()) { "Could not encrypt preference" }
        val editor = preferences.edit()
        editor.putString(field, encrypted)
        check(editor.commit()) { "Could not persist encrypted preference" }
    }

    override fun getDecryptedString(field: String): String? {
        val encryptedString = preferences.getString(field)
        return encryptedString?.let { encryptionUtil.decrypt(it) }
    }

    override fun hasKey(field: String): Boolean {
        return preferences.contains(field)
    }

    override fun removeKey(field: String) {
        preferences.removeField(field)
    }
}
