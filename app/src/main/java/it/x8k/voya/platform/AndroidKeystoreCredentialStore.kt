package it.x8k.voya.platform

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import it.x8k.voya.core.CREDENTIAL_PREFERENCES_NAME
import it.x8k.voya.core.CredentialPayload
import it.x8k.voya.core.CredentialProtection
import it.x8k.voya.core.CredentialStore
import it.x8k.voya.core.CredentialStoreException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class AndroidKeystoreCredentialStore(context: Context) : CredentialStore {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(
        CREDENTIAL_PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )
    private val keyStore by lazy {
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    }

    override fun hasCredential(): Boolean =
        !preferences.getString(KEY_PAYLOAD, null).isNullOrBlank()

    override fun protection(): CredentialProtection {
        if (!hasCredential()) {
            return CredentialProtection.NOT_CONFIGURED
        }
        return storedProtection()
    }

    override fun readCredential(): String? {
        val encoded = preferences.getString(KEY_PAYLOAD, null) ?: return null
        return try {
            val payload = CredentialPayload.decode(encoded)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getExistingKey(),
                GCMParameterSpec(GCM_TAG_BITS, payload.iv),
            )
            cipher.updateAAD(AAD)
            val plaintext = cipher.doFinal(payload.ciphertext)
            try {
                String(plaintext, Charsets.UTF_8).also {
                    if (it.isBlank()) {
                        throw CredentialStoreException()
                    }
                }
            } finally {
                plaintext.fill(0)
            }
        } catch (_: Exception) {
            throw CredentialStoreException()
        }
    }

    override fun writeCredential(credential: String) {
        val normalized = credential.trim()
        if (normalized.isEmpty() || normalized.length > MAX_CREDENTIAL_CHARS) {
            throw CredentialStoreException()
        }
        try {
            val (key, protection) = getOrCreateKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(AAD)
            val plaintext = normalized.toByteArray(Charsets.UTF_8)
            val ciphertext = try {
                cipher.doFinal(plaintext)
            } finally {
                plaintext.fill(0)
            }
            val encoded = CredentialPayload.encode(cipher.iv, ciphertext)
            val committed = preferences.edit()
                .putString(KEY_PAYLOAD, encoded)
                .putString(KEY_PROTECTION, protection.name)
                .commit()
            if (!committed) {
                throw CredentialStoreException()
            }
        } catch (_: Exception) {
            throw CredentialStoreException()
        }
    }

    override fun clearCredential() {
        try {
            if (!preferences.edit().clear().commit()) {
                throw CredentialStoreException()
            }
            keyStore.deleteEntry(KEY_ALIAS)
        } catch (_: Exception) {
            throw CredentialStoreException()
        }
    }

    private fun getExistingKey(): SecretKey {
        keyStore.load(null)
        return keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            ?: throw CredentialStoreException()
    }

    private fun getOrCreateKey(): Pair<SecretKey, CredentialProtection> {
        keyStore.load(null)
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let {
            return it to storedProtection()
        }
        val strongBoxAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        if (strongBoxAvailable) {
            try {
                return generateKey(true) to CredentialProtection.STRONGBOX
            } catch (_: GeneralSecurityException) {
                return generateKey(false) to CredentialProtection.ANDROID_KEYSTORE
            }
        }
        return generateKey(false) to CredentialProtection.ANDROID_KEYSTORE
    }

    private fun generateKey(strongBox: Boolean): SecretKey {
        val builder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setIsStrongBoxBacked(strongBox)
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(builder.build())
        return generator.generateKey()
    }

    private fun storedProtection(): CredentialProtection =
        if (preferences.getString(KEY_PROTECTION, null) == CredentialProtection.STRONGBOX.name) {
            CredentialProtection.STRONGBOX
        } else {
            CredentialProtection.ANDROID_KEYSTORE
        }

    private companion object {
        const val KEY_PAYLOAD = "mistral_api_key_encrypted"
        const val KEY_PROTECTION = "keystore_protection"
        const val KEY_ALIAS = "voya_mistral_credential_v1"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
        const val MAX_CREDENTIAL_CHARS = 512
        val AAD = "voya-mistral-api-key-v1".toByteArray(Charsets.UTF_8)
    }
}
