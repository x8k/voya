package it.x8k.brezza.core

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
