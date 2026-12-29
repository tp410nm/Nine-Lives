package com.example.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.data.model.OAuthTokens
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Device-local credential vault encrypted with AES-256-GCM backed by Android Keystore.
 *
 * OAuth access tokens, refresh tokens, and resumable upload URLs are strictly stored
 * inside this encrypted local vault (never written to Firestore or exposed in UI state).
 * SharedPreferences file is excluded from Android backup via manifest `allowBackup=false`.
 */
class CredentialVault(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    fun saveTokens(accountId: String, tokens: OAuthTokens) {
        val json = JSONObject().apply {
            put("accessToken", tokens.accessToken)
            put("refreshToken", tokens.refreshToken ?: JSONObject.NULL)
            put("expiresAtEpochMs", tokens.expiresAtEpochMs)
            put("scope", tokens.scope ?: JSONObject.NULL)
        }.toString()
        putEncrypted("tok_$accountId", json)
    }

    fun getTokens(accountId: String): OAuthTokens? {
        val plaintext = getDecrypted("tok_$accountId") ?: return null
        return try {
            val json = JSONObject(plaintext)
            val access = json.optString("accessToken", "").takeIf { it.isNotBlank() } ?: return null
            val refresh = if (json.isNull("refreshToken")) null else json.optString("refreshToken").takeIf { it.isNotBlank() }
            val expiresAt = json.optLong("expiresAtEpochMs", 0L)
            val scope = if (json.isNull("scope")) null else json.optString("scope").takeIf { it.isNotBlank() }
            OAuthTokens(
                accessToken = access,
                refreshToken = refresh,
                expiresAtEpochMs = expiresAt,
                scope = scope
            )
        } catch (_: Exception) {
            null
        }
    }

    fun removeTokens(accountId: String) {
        synchronized(lock) {
            prefs.edit().remove("tok_$accountId").commit()
        }
    }

    fun hasTokens(accountId: String): Boolean = getTokens(accountId) != null

    /**
     * Stores pending PKCE OAuth state (userId + codeVerifier + target account metadata) transiently
     * during the browser authorization round-trip.
     */
    fun savePendingOAuthState(
        state: String,
        codeVerifier: String,
        reconnectAccountId: String?,
        userId: String = ""
    ) {
        val json = JSONObject().apply {
            put("state", state)
            put("codeVerifier", codeVerifier)
            put("reconnectAccountId", reconnectAccountId ?: JSONObject.NULL)
            put("userId", userId)
            put("createdAt", System.currentTimeMillis())
        }.toString()
        putEncrypted(KEY_PENDING_OAUTH, json)
    }

    fun consumePendingOAuthState(): PendingOAuthState? {
        val plaintext = getDecrypted(KEY_PENDING_OAUTH) ?: return null
        synchronized(lock) {
            prefs.edit().remove(KEY_PENDING_OAUTH).commit()
        }
        return try {
            val json = JSONObject(plaintext)
            val createdAt = json.optLong("createdAt", 0L)
            // Expire PKCE state after 10 minutes
            if (System.currentTimeMillis() - createdAt > 10 * 60_000L) return null
            val state = json.optString("state").takeIf { it.isNotBlank() } ?: return null
            val verifier = json.optString("codeVerifier").takeIf { it.isNotBlank() } ?: return null
            val reconnectId = if (json.isNull("reconnectAccountId")) null else json.optString("reconnectAccountId").takeIf { it.isNotBlank() }
            val userId = json.optString("userId", "")
            PendingOAuthState(state, verifier, reconnectId, userId)
        } catch (_: Exception) {
            null
        }
    }

    private fun putEncrypted(key: String, plaintext: String) {
        synchronized(lock) {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val encodedIv = Base64.encodeToString(iv, Base64.NO_WRAP)
            val encodedCt = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
            prefs.edit().putString(key, "v1:$encodedIv:$encodedCt").commit()
        }
    }

    private fun getDecrypted(key: String): String? {
        val blob = synchronized(lock) { prefs.getString(key, null) } ?: return null
        return try {
            val parts = blob.split(":")
            if (parts.size != 3 || parts[0] != "v1") return null
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val ciphertext = Base64.decode(parts[2], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val spec = GCMParameterSpec(GCM_TAG_BITS, iv)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), spec)
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    data class PendingOAuthState(
        val state: String,
        val codeVerifier: String,
        val reconnectAccountId: String?,
        val userId: String = ""
    )

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "nine_lives_oauth_aes256_gcm_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val PREFS_NAME = "nine_lives_secure_vault"
        private const val KEY_PENDING_OAUTH = "pending_oauth_pkce_state"
    }
}
