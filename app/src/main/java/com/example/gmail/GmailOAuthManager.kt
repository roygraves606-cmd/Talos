package com.example.gmail

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.browser.customtabs.CustomTabsIntent
import com.example.security.KeystoreCryptoManager
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

data class GmailAuthState(
    val isConnected: Boolean = false,
    val accountEmail: String? = null,
    val hasClientIdConfigured: Boolean = false,
    val statusMessage: String = "Not connected"
)

/**
 * Implements Google OAuth 2.0 Authorization Code Flow with PKCE (no client secret embedded).
 * Tokens are encrypted at rest inside Android Keystore via KeystoreCryptoManager.
 */
class GmailOAuthManager(
    private val context: Context,
    private val crypto: KeystoreCryptoManager
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })

    private val _authState = MutableStateFlow(GmailAuthState())
    val authState: StateFlow<GmailAuthState> = _authState.asStateFlow()

    @Volatile
    private var pendingCodeVerifier: String? = null

    @Volatile
    private var pendingClientId: String? = null

    init {
        scope.launch {
            val loaded = loadInitialState()
            _authState.value = _authState.value.copy(
                isConnected = loaded.isConnected,
                accountEmail = loaded.accountEmail,
                statusMessage = loaded.statusMessage
            )
        }
    }

    private fun loadInitialState(): GmailAuthState {
        return runCatching {
            val token = crypto.getSecret(KeystoreCryptoManager.KEY_GMAIL_ACCESS_TOKEN)
            val email = crypto.getSecret(KeystoreCryptoManager.KEY_GMAIL_ACCOUNT_EMAIL)
            GmailAuthState(
                isConnected = !token.isNullOrBlank(),
                accountEmail = email,
                statusMessage = if (!token.isNullOrBlank()) "Connected (${email ?: "Google Account"})" else "Not connected"
            )
        }.getOrDefault(GmailAuthState())
    }

    fun updateClientIdAvailability(clientId: String) {
        _authState.value = _authState.value.copy(hasClientIdConfigured = clientId.isNotBlank())
    }

    fun startOAuthFlow(clientId: String): Result<Unit> {
        val trimmed = clientId.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(
                IllegalStateException(
                    "Enter your Google OAuth 2.0 Client ID in Settings -> Gmail MCP first."
                )
            )
        }
        val verifier = generateCodeVerifier()
        val challenge = generateCodeChallenge(verifier)
        pendingCodeVerifier = verifier
        pendingClientId = trimmed

        val authUri = Uri.parse(AUTH_ENDPOINT).buildUpon()
            .appendQueryParameter("client_id", trimmed)
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", GMAIL_SCOPES)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("access_type", "offline")
            .appendQueryParameter("prompt", "consent")
            .build()

        return try {
            val customTabsIntent = CustomTabsIntent.Builder().build()
            customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            customTabsIntent.launchUrl(context, authUri)
            _authState.value = _authState.value.copy(statusMessage = "Waiting for Google consent...")
            Result.success(Unit)
        } catch (e: Exception) {
            // Fallback to default browser VIEW intent
            try {
                val browserIntent = Intent(Intent.ACTION_VIEW, authUri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(browserIntent)
                Result.success(Unit)
            } catch (e2: Exception) {
                Result.failure(e2)
            }
        }
    }

    suspend fun handleRedirectIntent(intent: Intent?, fallbackClientId: String): Result<String> =
        withContext(Dispatchers.IO) {
            val data = intent?.data ?: return@withContext Result.failure(IllegalArgumentException("No redirect URI."))
            if (data.scheme != REDIRECT_SCHEME || data.path != REDIRECT_PATH) {
                return@withContext Result.failure(IllegalArgumentException("Unrelated redirect URI."))
            }
            val error = data.getQueryParameter("error")
            if (!error.isNullOrBlank()) {
                _authState.value = _authState.value.copy(statusMessage = "OAuth denied: $error")
                return@withContext Result.failure(IllegalStateException("Google OAuth failed: $error"))
            }
            val code = data.getQueryParameter("code")
                ?: return@withContext Result.failure(IllegalStateException("Missing authorization code."))
            val verifier = pendingCodeVerifier
                ?: return@withContext Result.failure(IllegalStateException("Missing PKCE verifier; restart OAuth."))
            val clientId = (pendingClientId ?: fallbackClientId).trim()
            if (clientId.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Missing OAuth Client ID."))
            }

            try {
                val formBody = FormBody.Builder()
                    .add("client_id", clientId)
                    .add("code", code)
                    .add("code_verifier", verifier)
                    .add("redirect_uri", REDIRECT_URI)
                    .add("grant_type", "authorization_code")
                    .build()

                val request = Request.Builder().url(TOKEN_ENDPOINT).post(formBody).build()
                httpClient.newCall(request).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        return@withContext Result.failure(IllegalStateException("Token exchange failed (${resp.code}): $bodyStr"))
                    }
                    val json = JSONObject(bodyStr)
                    val accessToken = json.getString("access_token")
                    val refreshToken = json.optString("refresh_token", "")
                    val expiresIn = json.optLong("expires_in", 3600L)
                    val expiryMs = System.currentTimeMillis() + (expiresIn - 60L) * 1000L

                    crypto.putSecret(KeystoreCryptoManager.KEY_GMAIL_ACCESS_TOKEN, accessToken)
                    if (refreshToken.isNotBlank()) {
                        crypto.putSecret(KeystoreCryptoManager.KEY_GMAIL_REFRESH_TOKEN, refreshToken)
                    }
                    crypto.putSecret(KeystoreCryptoManager.KEY_GMAIL_TOKEN_EXPIRY, expiryMs.toString())

                    val email = fetchUserProfileEmail(accessToken)
                    if (!email.isNullOrBlank()) {
                        crypto.putSecret(KeystoreCryptoManager.KEY_GMAIL_ACCOUNT_EMAIL, email)
                    }

                    pendingCodeVerifier = null
                    _authState.value = GmailAuthState(
                        isConnected = true,
                        accountEmail = email,
                        hasClientIdConfigured = true,
                        statusMessage = "Connected (${email ?: "Authorized"})"
                    )
                    Result.success(email ?: "Authorized")
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun getValidAccessToken(clientId: String): String? = withContext(Dispatchers.IO) {
        val current = crypto.getSecret(KeystoreCryptoManager.KEY_GMAIL_ACCESS_TOKEN)
        val expiry = crypto.getSecret(KeystoreCryptoManager.KEY_GMAIL_TOKEN_EXPIRY)?.toLongOrNull() ?: 0L
        if (!current.isNullOrBlank() && System.currentTimeMillis() < expiry) {
            return@withContext current
        }
        val refresh = crypto.getSecret(KeystoreCryptoManager.KEY_GMAIL_REFRESH_TOKEN)
        if (refresh.isNullOrBlank() || clientId.isBlank()) return@withContext current

        return@withContext try {
            val formBody = FormBody.Builder()
                .add("client_id", clientId.trim())
                .add("refresh_token", refresh)
                .add("grant_type", "refresh_token")
                .build()
            val req = Request.Builder().url(TOKEN_ENDPOINT).post(formBody).build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext current
                val json = JSONObject(resp.body?.string().orEmpty())
                val newAccess = json.getString("access_token")
                val expiresIn = json.optLong("expires_in", 3600L)
                crypto.putSecret(KeystoreCryptoManager.KEY_GMAIL_ACCESS_TOKEN, newAccess)
                crypto.putSecret(
                    KeystoreCryptoManager.KEY_GMAIL_TOKEN_EXPIRY,
                    (System.currentTimeMillis() + (expiresIn - 60L) * 1000L).toString()
                )
                newAccess
            }
        } catch (_: Exception) {
            current
        }
    }

    fun disconnect() {
        crypto.removeSecret(KeystoreCryptoManager.KEY_GMAIL_ACCESS_TOKEN)
        crypto.removeSecret(KeystoreCryptoManager.KEY_GMAIL_REFRESH_TOKEN)
        crypto.removeSecret(KeystoreCryptoManager.KEY_GMAIL_TOKEN_EXPIRY)
        crypto.removeSecret(KeystoreCryptoManager.KEY_GMAIL_ACCOUNT_EMAIL)
        _authState.value = _authState.value.copy(
            isConnected = false,
            accountEmail = null,
            statusMessage = "Disconnected"
        )
    }

    private fun fetchUserProfileEmail(accessToken: String): String? {
        return try {
            val req = Request.Builder()
                .url("https://gmail.googleapis.com/gmail/v1/users/me/profile")
                .addHeader("Authorization", "Bearer $accessToken")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                JSONObject(resp.body?.string().orEmpty()).optString("emailAddress").takeIf { it.isNotBlank() }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun generateCodeVerifier(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun generateCodeChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    companion object {
        private const val AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        private const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        const val REDIRECT_SCHEME = "com.aistudio.localmind.x7k9m2"
        const val REDIRECT_PATH = "/oauth2redirect"
        const val REDIRECT_URI = "$REDIRECT_SCHEME:$REDIRECT_PATH"
        private const val GMAIL_SCOPES =
            "https://www.googleapis.com/auth/gmail.readonly https://www.googleapis.com/auth/gmail.compose https://www.googleapis.com/auth/gmail.send"
    }
}
