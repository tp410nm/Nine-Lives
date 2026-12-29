package com.example.data.network

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import com.example.BuildConfig
import com.example.data.model.OAuthTokens
import com.example.data.security.CredentialVault
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages independent OAuth 2.0 Authorization Code + PKCE (S256) connections for up to 9
 * Google Drive accounts. Completely isolated from Firebase Authentication so users can sign
 * into Nine Lives with one identity and connect up to nine different Google Drive accounts.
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

    fun buildAuthorizationIntent(reconnectAccountId: String? = null): Result<Intent> {
        if (!isConfigured) {
            return Result.failure(
                IllegalStateException(
                    "Google Drive OAuth Client ID is not configured. Set GOOGLE_DRIVE_OAUTH_CLIENT_ID in the AI Studio Secrets panel."
                )
            )
        }
        val state = randomUrlSafeString(24)
        val codeVerifier = randomUrlSafeString(64)
        val codeChallenge = sha256Base64Url(codeVerifier)

        vault.savePendingOAuthState(
            state = state,
            codeVerifier = codeVerifier,
            reconnectAccountId = reconnectAccountId
        )

        val uri = Uri.parse(AUTH_ENDPOINT).buildUpon()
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
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return Result.success(intent)
    }

    suspend fun handleRedirectUri(uri: Uri): Result<ConnectedOAuthResult> {
        val error = uri.getQueryParameter("error")
        if (!error.isNullOrBlank()) {
            vault.consumePendingOAuthState()
            val desc = uri.getQueryParameter("error_description") ?: error
            return Result.failure(IllegalStateException("Google authorization denied: $desc"))
        }

        val code = uri.getQueryParameter("code")
        val returnedState = uri.getQueryParameter("state")
        if (code.isNullOrBlank() || returnedState.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("Missing authorization code or state parameter."))
        }

        val pending = vault.consumePendingOAuthState()
            ?: return Result.failure(IllegalStateException("OAuth session expired or missing. Please try connecting again."))

        if (pending.state != returnedState) {
            return Result.failure(SecurityException("OAuth state verification failed. Request aborted for security."))
        }

        if (!isConfigured) {
            return Result.failure(IllegalStateException("GOOGLE_DRIVE_OAUTH_CLIENT_ID is not configured."))
        }

        val tokenResp = oAuthApi.exchangeAuthorizationCode(
            clientId = clientId,
            code = code,
            codeVerifier = pending.codeVerifier,
            redirectUri = REDIRECT_URI
        )

        val body = tokenResp.body()
        if (!tokenResp.isSuccessful || body?.access_token.isNullOrBlank()) {
            val message = body?.error_description ?: body?.error ?: "HTTP ${tokenResp.code()}"
            return Result.failure(IllegalStateException("Failed to exchange OAuth code: $message"))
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
            ?: return Result.failure(IllegalStateException("Could not read Google account email (HTTP ${userInfoResp.code()})."))

        return Result.success(
            ConnectedOAuthResult(
                googleAccountKey = userInfo.id ?: email,
                email = email,
                displayName = userInfo.name?.takeIf { it.isNotBlank() } ?: email.substringBefore("@"),
                avatarUrl = userInfo.picture,
                tokens = tokens,
                reconnectAccountId = pending.reconnectAccountId
            )
        )
    }

    /**
     * Returns a valid Bearer access token for the specified account, refreshing transparently
     * via the encrypted refresh token when expired or expiring within 2 minutes.
     */
    suspend fun getValidAccessToken(accountId: String): Result<String> {
        val mutex = refreshMutexes.getOrPut(accountId) { Mutex() }
        return mutex.withLock {
            val stored = vault.getTokens(accountId)
                ?: return@withLock Result.failure(ReauthRequiredException("No stored credentials for account."))

            if (!stored.isExpiredOrExpiringSoon()) {
                return@withLock Result.success(stored.accessToken)
            }

            val refreshToken = stored.refreshToken
                ?: return@withLock Result.failure(ReauthRequiredException("Access token expired and no refresh token is available. Reconnect account."))

            if (!isConfigured) {
                return@withLock Result.failure(IllegalStateException("GOOGLE_DRIVE_OAUTH_CLIENT_ID is not configured."))
            }

            val resp = oAuthApi.refreshAccessToken(
                clientId = clientId,
                refreshToken = refreshToken
            )
            val body = resp.body()
            if (!resp.isSuccessful || body?.access_token.isNullOrBlank()) {
                val errCode = body?.error ?: ""
                if (resp.code() == 400 || resp.code() == 401 || errCode == "invalid_grant") {
                    vault.removeTokens(accountId)
                    return@withLock Result.failure(
                        ReauthRequiredException("Google Drive permission expired or was revoked. Reconnect this account.")
                    )
                }
                return@withLock Result.failure(
                    IllegalStateException("Token renewal failed: ${body?.error_description ?: "HTTP ${resp.code()}"}")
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
        val reconnectAccountId: String?
    )

    class ReauthRequiredException(message: String) : Exception(message)

    companion object {
        const val REDIRECT_SCHEME = "com.aistudio.ninelives.kqvxmz"
        const val REDIRECT_PATH = "/oauth2redirect"
        const val REDIRECT_URI = "$REDIRECT_SCHEME:$REDIRECT_PATH"
        private const val AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        private const val SCOPES = "openid email profile https://www.googleapis.com/auth/drive"
    }
}
