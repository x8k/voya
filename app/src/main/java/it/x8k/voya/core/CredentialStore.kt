package it.x8k.voya.core

const val CREDENTIAL_PREFERENCES_NAME = "voya_credentials"

enum class CredentialProtection {
    NOT_CONFIGURED,
    ANDROID_KEYSTORE,
    STRONGBOX,
}

interface CredentialStore {
    fun hasCredential(): Boolean
    fun protection(): CredentialProtection
    fun readCredential(): String?
    fun writeCredential(credential: String)
    fun clearCredential()
}

class CredentialStoreException : Exception()
