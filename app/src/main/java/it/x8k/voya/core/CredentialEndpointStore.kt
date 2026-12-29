package it.x8k.voya.core

interface CredentialEndpointStore {
    fun readEndpoint(): String?
    fun writeEndpoint(endpoint: String)
}
