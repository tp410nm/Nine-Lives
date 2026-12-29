package com.example.data.network

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.core.net.toUri
import com.example.BuildConfig
import com.example.data.model.OAuthTokens
import com.example.data.security.CredentialVault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages independent OAuth 2.0 Authorization Code + PKCE (S256) connections for up to 9
 * Google Drive accounts. Completely isolated from app authentication.
 */
class GoogleOAuthManager(
    private val vault: CredentialVault,
    private val oAuthApi: GoogleOAuthApi = NetworkClient.oAuthApi
) {
    private val refreshMutexes = ConcurrentHashMap<String, Mutex>()

    val clientId: String
        get() = BuildConfig.GOOGLE_DRIVE_OAUTH_CLIENT_ID.trim()

    val isConfigured: Boolean
        get() = clientId.isNotBlank() && !clientId.startsWith("MY_")

    fun buildAuthorizationIntent(
        reconnectAccountId: String? = null,
        userId: String = ""
    ): Result<Intent> {
        if (!isConfigured) {
            return Result.failure(
                IllegalStateException("GOOGLE_DRIVE_OAUTH_CLIENT_ID not configured.")
            )
        }
        val state = randomUrlSafeString(24)
        val codeVerifier = randomUrlSafeString(64)
        val codeChallenge = sha256Base64Url(codeVerifier)

        vault.savePendingOAuthState(
            state = state,
            codeVerifier = codeVerifier,
            reconnectAccountId = reconnectAccountId,
            userId = userId
        )

        val uri = AUTH_ENDPOINT.toUri().buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", SCOPES)
            .appendQueryParameter("access_type", "offline")
            .appendQueryParameter("prompt", "select_account consent")
            .appendQueryParameter("include_granted_scopes", "false")
            .appendQueryParameter("code_challenge", codeChallenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("state", state)
            .build()

        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return Result.success(intent)
    }

    suspend fun handleRedirectUri(uri: Uri): Result<ConnectedOAuthResult> {
        val error = uri.getQueryParameter("error")
        if (!error.isNullOrBlank()) {
            vault.consumePendingOAuthState()
            val desc = uri.getQueryParameter("error_description") ?: error
            return Result.failure(IllegalStateException("Authorization denied: $desc"))
        }

        val code = uri.getQueryParameter("code")
        val returnedState = uri.getQueryParameter("state")
        if (code.isNullOrBlank() || returnedState.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("Missing OAuth code or state."))
        }

        val pending = vault.consumePendingOAuthState()
            ?: return Result.failure(IllegalStateException("OAuth session expired. Try again."))

        if (pending.state != returnedState) {
            return Result.failure(SecurityException("OAuth state mismatch. Aborted."))
        }

        if (!isConfigured) {
            return Result.failure(IllegalStateException("GOOGLE_DRIVE_OAUTH_CLIENT_ID not configured."))
        }

        return try {
            val tokenResp = oAuthApi.exchangeAuthorizationCode(
                clientId = clientId,
                code = code,
                codeVerifier = pending.codeVerifier,
                redirectUri = REDIRECT_URI
            )

            val body = tokenResp.body()
            if (!tokenResp.isSuccessful || body?.access_token.isNullOrBlank()) {
                val (errCode, errDesc) = parseOAuthError(tokenResp.errorBody()?.string())
                val message = body?.error_description ?: errDesc ?: body?.error ?: errCode ?: "HTTP ${tokenResp.code()}"
                return Result.failure(IllegalStateException("OAuth exchange failed: $message"))
            }

            val tokens = OAuthTokens(
                accessToken = body.access_token,
                refreshToken = body.refresh_token,
                expiresAtEpochMs = System.currentTimeMillis() + (body.expires_in.coerceAtLeast(60L) * 1000L),
                scope = body.scope
            )

            val userInfoResp = oAuthApi.getUserInfo("Bearer ${tokens.accessToken}")
            val userInfo = userInfoResp.body()
            val email = userInfo?.email?.takeIf { it.isNotBlank() }
                ?: return Result.failure(IllegalStateException("Could not read Google email (HTTP ${userInfoResp.code()})."))

            Result.success(
                ConnectedOAuthResult(
                    googleAccountKey = userInfo.id ?: email,
                    email = email,
                    displayName = userInfo.name?.takeIf { it.isNotBlank() } ?: email.substringBefore("@"),
                    avatarUrl = userInfo.picture,
                    tokens = tokens,
                    reconnectAccountId = pending.reconnectAccountId,
                    userId = pending.userId
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IllegalStateException(e.localizedMessage ?: "Network error during OAuth.", e))
        }
    }

    /**
     * Returns a valid Bearer access token for the specified account, refreshing transparently
     * via the encrypted refresh token when expired or expiring within 2 minutes.
     */
    suspend fun getValidAccessToken(accountId: String): Result<String> {
        val mutex = refreshMutexes.getOrPut(accountId) { Mutex() }
        return mutex.withLock {
            val stored = vault.getTokens(accountId)
                ?: return@withLock Result.failure(ReauthRequiredException("No local credentials. Reconnect Drive."))

            if (!stored.isExpiredOrExpiringSoon()) {
                return@withLock Result.success(stored.accessToken)
            }

            val refreshToken = stored.refreshToken
                ?: return@withLock Result.failure(ReauthRequiredException("Session expired. Reconnect Drive."))

            if (!isConfigured) {
                return@withLock Result.failure(IllegalStateException("GOOGLE_DRIVE_OAUTH_CLIENT_ID not configured."))
            }

            try {
                val resp = oAuthApi.refreshAccessToken(
                    clientId = clientId,
                    refreshToken = refreshToken
                )
                val body = resp.body()
                if (!resp.isSuccessful || body?.access_token.isNullOrBlank()) {
                    val (parsedCode, parsedDesc) = parseOAuthError(resp.errorBody()?.string())
                    val errCode = body?.error ?: parsedCode.orEmpty()
                    val errDesc = body?.error_description ?: parsedDesc
                    if (resp.code() == 401 || errCode == "invalid_grant") {
                        vault.removeTokens(accountId)
                        return@withLock Result.failure(
                            ReauthRequiredException("Drive access revoked. Reconnect this account.")
                        )
                    }
                    return@withLock Result.failure(
                        IllegalStateException("Token refresh failed: ${errDesc ?: errCode.ifBlank { "HTTP ${resp.code()}" }}")
                    )
                }

                val refreshed = OAuthTokens(
                    accessToken = body.access_token,
                    // Google rarely returns a new refresh_token on refresh; preserve existing one.
                    refreshToken = body.refresh_token ?: refreshToken,
                    expiresAtEpochMs = System.currentTimeMillis() + (body.expires_in.coerceAtLeast(60L) * 1000L),
                    scope = body.scope ?: stored.scope
                )
                vault.saveTokens(accountId, refreshed)
                Result.success(refreshed.accessToken)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(IllegalStateException(e.localizedMessage ?: "Network error refreshing token.", e))
            }
        }
    }

    suspend fun revokeAndClear(accountId: String) {
        val tokens = vault.getTokens(accountId)
        val tokenToRevoke = tokens?.refreshToken ?: tokens?.accessToken
        if (!tokenToRevoke.isNullOrBlank()) {
            try {
                oAuthApi.revokeToken(tokenToRevoke)
            } catch (_: Exception) {
                // Local vault wipe still proceeds even if network revoke fails.
            }
        }
        vault.removeTokens(accountId)
    }

    fun isOAuthRedirect(intent: Intent?): Boolean {
        val data = intent?.data ?: return false
        return data.scheme == REDIRECT_SCHEME && data.path == REDIRECT_PATH
    }

    private fun randomUrlSafeString(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    private fun sha256Base64Url(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    data class ConnectedOAuthResult(
        val googleAccountKey: String,
        val email: String,
        val displayName: String,
        val avatarUrl: String?,
        val tokens: OAuthTokens,
        val reconnectAccountId: String?,
        val userId: String = ""
    )

    class ReauthRequiredException(message: String) : Exception(message)

    companion object {
        const val REDIRECT_SCHEME = "com.aistudio.ninelives.kqvxmz"
        const val REDIRECT_PATH = "/oauth2redirect"
        const val REDIRECT_URI = "$REDIRECT_SCHEME:$REDIRECT_PATH"
        private const val AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        private const val SCOPES = "openid email profile https://www.googleapis.com/auth/drive"

        internal fun parseOAuthError(errorBody: String?): Pair<String?, String?> {
            if (errorBody.isNullOrBlank()) return null to null
            return try {
                val adapter = com.squareup.moshi.Moshi.Builder().build()
                    .adapter(OAuthTokenResponse::class.java)
                val parsed = adapter.fromJson(errorBody)
                val code = parsed?.error?.takeIf { it.isNotBlank() }
                val desc = parsed?.error_description?.takeIf { it.isNotBlank() }
                code to desc
            } catch (_: Exception) {
                null to null
            }
        }
    }
}
