package it.x8k.voya.platform

import android.content.Context
import it.x8k.voya.assistant.MistralEndpoint
import it.x8k.voya.core.CREDENTIAL_PREFERENCES_NAME
import it.x8k.voya.core.CredentialEndpointStore
import it.x8k.voya.core.CredentialStoreException

class SharedPreferencesCredentialEndpointStore(context: Context) : CredentialEndpointStore {
    private val preferences = context.applicationContext.getSharedPreferences(
        CREDENTIAL_PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    override fun readEndpoint(): String? = preferences.getString(KEY_ENDPOINT, null)

    override fun writeEndpoint(endpoint: String) {
        val normalized = MistralEndpoint.validate(endpoint)
        val committed = preferences.edit()
            .putString(KEY_ENDPOINT, normalized)
            .commit()
        if (!committed) {
            throw CredentialStoreException()
        }
    }

    private companion object {
        const val KEY_ENDPOINT = "mistral_credential_endpoint"
    }
}
