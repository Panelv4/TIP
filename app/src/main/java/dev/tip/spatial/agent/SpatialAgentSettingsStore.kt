package dev.tip.spatial.agent

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.tip.core.agent.SpatialAgentMemory
import org.json.JSONArray
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Local provider preferences. The optional API key is AES-GCM encrypted with a non-exportable Android Keystore key. */
class SpatialAgentSettingsStore(context: Context) {
    data class Settings(
        val useRemoteProvider: Boolean = false,
        val endpoint: String = DEFAULT_ENDPOINT,
        val model: String = "",
        val apiKey: String? = null,
        val allowRemoteSpatialContext: Boolean = false,
    )

    private val preferences = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun load(): Settings = Settings(
        useRemoteProvider = preferences.getBoolean(KEY_USE_REMOTE, false),
        endpoint = preferences.getString(KEY_ENDPOINT, DEFAULT_ENDPOINT) ?: DEFAULT_ENDPOINT,
        model = preferences.getString(KEY_MODEL, "") ?: "",
        apiKey = decrypt(preferences.getString(KEY_ENCRYPTED_API_KEY, null)),
        allowRemoteSpatialContext = preferences.getBoolean(KEY_REMOTE_CONSENT, false),
    )

    @Synchronized
    @Throws(IOException::class)
    fun save(
        useRemoteProvider: Boolean,
        endpoint: String,
        model: String,
        newApiKey: String?,
        allowRemoteSpatialContext: Boolean,
        clearApiKey: Boolean = false,
    ) {
        val key = newApiKey?.trim()
        val editor = preferences.edit()
            .putBoolean(KEY_USE_REMOTE, useRemoteProvider)
            .putString(KEY_ENDPOINT, endpoint.trim())
            .putString(KEY_MODEL, model.trim())
            .putBoolean(KEY_REMOTE_CONSENT, allowRemoteSpatialContext)
        when {
            clearApiKey -> editor.remove(KEY_ENCRYPTED_API_KEY)
            !key.isNullOrEmpty() -> editor.putString(KEY_ENCRYPTED_API_KEY, encrypt(key))
            else -> Unit // An empty password field keeps an already encrypted key unchanged.
        }
        if (!editor.commit()) throw IOException("Could not save local spatial-agent settings.")
    }

    @Synchronized
    fun clearApiKey() {
        preferences.edit().remove(KEY_ENCRYPTED_API_KEY).commit()
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val packed = cipher.iv + encrypted
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String?): String? {
        if (encoded.isNullOrBlank()) return null
        return runCatching {
            val packed = Base64.decode(encoded, Base64.NO_WRAP)
            require(packed.size > GCM_IV_LENGTH_BYTES)
            val iv = packed.copyOfRange(0, GCM_IV_LENGTH_BYTES)
            val encrypted = packed.copyOfRange(GCM_IV_LENGTH_BYTES, packed.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            String(cipher.doFinal(encrypted), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        const val DEFAULT_ENDPOINT = "https://api.openai.com/v1/chat/completions"
        private const val PREFS_NAME = "tip_spatial_agent_settings"
        private const val KEY_USE_REMOTE = "use_remote_provider"
        private const val KEY_ENDPOINT = "endpoint"
        private const val KEY_MODEL = "model"
        private const val KEY_ENCRYPTED_API_KEY = "encrypted_api_key"
        private const val KEY_REMOTE_CONSENT = "allow_remote_spatial_context"
        private const val KEY_ALIAS = "tip.spatial.agent.key.v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128
    }
}

/** Persistent local-only notes; they are attached to remote requests only when the separate consent is enabled. */
class SharedPreferencesSpatialAgentMemory(context: Context) : SpatialAgentMemory {
    private val preferences = context.applicationContext.getSharedPreferences(MEMORY_PREFS, Context.MODE_PRIVATE)

    @Synchronized
    override fun notes(): List<String> {
        val raw = preferences.getString(KEY_NOTES, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index -> array.optString(index).takeIf { it.isNotBlank() } }
                .takeLast(MAX_NOTES)
        }.getOrDefault(emptyList())
    }

    @Synchronized
    override fun remember(note: String) {
        val clean = note.trim().take(MAX_NOTE_LENGTH)
        require(clean.isNotBlank())
        val updated = (notes().filterNot { it == clean } + clean).takeLast(MAX_NOTES)
        val array = JSONArray().also { result -> updated.forEach(result::put) }
        check(preferences.edit().putString(KEY_NOTES, array.toString()).commit()) {
            "Could not save local spatial-agent memory."
        }
    }

    @Synchronized
    fun clear() {
        preferences.edit().remove(KEY_NOTES).commit()
    }

    private companion object {
        const val MEMORY_PREFS = "tip_spatial_agent_memory"
        const val KEY_NOTES = "notes_json"
        const val MAX_NOTES = 40
        const val MAX_NOTE_LENGTH = 500
    }
}
