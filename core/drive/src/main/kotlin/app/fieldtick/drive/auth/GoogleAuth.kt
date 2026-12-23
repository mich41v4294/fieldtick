package app.fieldtick.drive.auth

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.util.Log
import app.fieldtick.drive.DriveClientConfig
import app.fieldtick.drive.DriveConfig
import app.fieldtick.drive.api.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.coroutines.resume

/** Supplies OAuth access tokens to the Drive client. */
interface AccessTokenSource {
    /**
     * A valid access token, refreshed if needed ([forceRefresh] after a 401).
     * @throws DriveAuthException if the user must sign in again or refresh failed.
     */
    suspend fun accessToken(forceRefresh: Boolean = false): String
}

/** Account connection used by the backup manager (production: [GoogleAuth]). */
interface DriveAuth : AccessTokenSource {
    val isSignedIn: Boolean
    fun accountEmail(): String?
    fun createSignInIntent(): Intent

    /** Completes sign-in from the activity result; returns the account e-mail if known. */
    suspend fun completeSignIn(data: Intent?): String?

    /** Revokes (best effort) and deletes the stored grant. */
    suspend fun signOut()
}

/**
 * Authentication problem. [signedOut] = the stored grant is unusable (revoked / expired / missing);
 * [retryable] = transient (network), try again later.
 */
class DriveAuthException(message: String, val signedOut: Boolean, val retryable: Boolean, cause: Throwable? = null) :
    Exception(message, cause)

/**
 * Google OAuth via AppAuth: authorization code + PKCE in a Custom Tab (works with Vanadium on
 * GrapheneOS; no Google Play services involved), refresh-token handling and revocation.
 */
class GoogleAuth(
    context: Context,
    private val config: DriveClientConfig,
    private val store: AuthStateStore,
    private val http: OkHttpClient,
) : DriveAuth {
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    @Volatile private var signInService: AuthorizationService? = null

    private val serviceConfig = AuthorizationServiceConfiguration(
        DriveConfig.AUTH_ENDPOINT.toUri(),
        DriveConfig.TOKEN_ENDPOINT.toUri(),
    )

    /** Cached (signedIn, email) so frequent state checks don't decrypt the store each time. */
    @Volatile private var snapshot: Pair<Boolean, String?>? = null

    private fun snapshot(): Pair<Boolean, String?> = snapshot
        ?: store.load().let { (it?.refreshToken != null) to it?.let(::emailOf) }.also { snapshot = it }

    override val isSignedIn: Boolean get() = snapshot().first

    /** E-mail from the stored ID token (scope `email`), if any. */
    override fun accountEmail(): String? = snapshot().second

    override fun createSignInIntent(): Intent {
        val request = AuthorizationRequest.Builder(serviceConfig, config.clientId, ResponseTypeValues.CODE, config.redirectUri)
            .setScopes(DriveConfig.SCOPES)
            // `consent` guarantees a refresh token even if the account granted access before.
            .setPromptValues(AuthorizationRequest.Prompt.SELECT_ACCOUNT, AuthorizationRequest.Prompt.CONSENT)
            .build()
        signInService?.dispose()
        val service = AuthorizationService(appContext)
        signInService = service
        return service.getAuthorizationRequestIntent(request)
    }

    /** Exchanges the authorization code from the sign-in result and stores the tokens. Returns the e-mail. */
    override suspend fun completeSignIn(data: Intent?): String? = mutex.withLock {
        val response = data?.let { AuthorizationResponse.fromIntent(it) }
        val error = data?.let { AuthorizationException.fromIntent(it) }
        if (response == null) {
            disposeSignInService()
            val msg = when {
                error == null -> "Sign-in was cancelled."
                error == AuthorizationException.GeneralErrors.USER_CANCELED_AUTH_FLOW -> "Sign-in was cancelled."
                else -> describe(error)
            }
            throw DriveAuthException(msg, signedOut = true, retryable = false, cause = error)
        }
        val state = AuthState(response, error)
        val service = signInService ?: AuthorizationService(appContext)
        try {
            val (tokenResponse, ex) = suspendCancellableCoroutine { cont ->
                service.performTokenRequest(response.createTokenExchangeRequest()) { r, e -> cont.resume(r to e) }
            }
            state.update(tokenResponse, ex)
            if (ex != null || tokenResponse == null) {
                throw DriveAuthException(describe(ex), signedOut = true, retryable = ex?.let(::isNetworkError) == true, cause = ex)
            }
            if (state.refreshToken == null) {
                throw DriveAuthException(
                    "Google did not issue a refresh token, so automatic backups would stop after an hour. " +
                        "Disconnect FieldTick at myaccount.google.com/permissions and sign in again.",
                    signedOut = true, retryable = false,
                )
            }
            store.save(state)
            snapshot = null
            emailOf(state)
        } finally {
            service.dispose()
            if (service === signInService) signInService = null
        }
    }

    override suspend fun accessToken(forceRefresh: Boolean): String = mutex.withLock {
        val state = store.load()
            ?: run {
                snapshot = null
                throw DriveAuthException("Not connected to Google Drive.", signedOut = true, retryable = false)
            }
        if (forceRefresh) state.needsTokenRefresh = true
        val service = AuthorizationService(appContext)
        try {
            val (token, ex) = suspendCancellableCoroutine { cont ->
                state.performActionWithFreshTokens(service) { access, _, e -> cont.resume(access to e) }
            }
            if (ex != null) {
                val kind = classify(ex)
                if (kind == AuthErrorKind.GRANT_INVALID) {
                    store.clear()
                    snapshot = null
                } else {
                    try { store.save(state) } catch (_: Exception) { }
                }
                throw DriveAuthException(describe(ex), signedOut = kind == AuthErrorKind.GRANT_INVALID, retryable = kind == AuthErrorKind.TRANSIENT, cause = ex)
            }
            store.save(state) // refresh updates access token / expiry (and possibly a rotated refresh token)
            token ?: throw DriveAuthException("Google returned no access token.", signedOut = false, retryable = true)
        } finally {
            service.dispose()
        }
    }

    /** Revokes the refresh token at Google (best effort) and forgets it locally. */
    override suspend fun signOut(): Unit = mutex.withLock {
        val token = store.load()?.let { it.refreshToken ?: it.accessToken }
        store.clear()
        snapshot = null
        disposeSignInService()
        if (token != null) {
            try {
                val req = Request.Builder().url(DriveConfig.REVOKE_ENDPOINT).post(FormBody.Builder().add("token", token).build()).build()
                http.newCall(req).await().close()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Token revocation failed (tokens are deleted locally anyway)", e)
            }
        }
    }

    private fun disposeSignInService() {
        signInService?.dispose()
        signInService = null
    }

    enum class AuthErrorKind { GRANT_INVALID, TRANSIENT, OTHER }

    companion object {
        private const val TAG = "GoogleAuth"

        fun emailOf(state: AuthState): String? =
            runCatching { state.parsedIdToken?.additionalClaims?.get("email") as? String }.getOrNull()

        fun isNetworkError(ex: AuthorizationException): Boolean =
            ex.type == AuthorizationException.TYPE_GENERAL_ERROR &&
                (ex.code == AuthorizationException.GeneralErrors.NETWORK_ERROR.code ||
                    ex.code == AuthorizationException.GeneralErrors.SERVER_ERROR.code)

        fun classify(ex: AuthorizationException): AuthErrorKind = when {
            ex.type == AuthorizationException.TYPE_OAUTH_TOKEN_ERROR &&
                (ex.error == "invalid_grant" || ex.error == "unauthorized_client" || ex.error == "invalid_client") -> AuthErrorKind.GRANT_INVALID
            isNetworkError(ex) -> AuthErrorKind.TRANSIENT
            else -> AuthErrorKind.OTHER
        }

        fun describe(ex: AuthorizationException?): String = when {
            ex == null -> "Sign-in failed."
            ex.type == AuthorizationException.TYPE_OAUTH_TOKEN_ERROR && ex.error == "invalid_grant" ->
                "Google access expired or was revoked. Sign in again. If this happens every week, set the " +
                    "OAuth consent screen to \"In production\" (testing-mode tokens expire after 7 days)."
            ex.type == AuthorizationException.TYPE_OAUTH_TOKEN_ERROR && (ex.error == "invalid_client" || ex.error == "unauthorized_client") ->
                "Google rejected this app's OAuth client. Check the client id, package name / SHA-1 and that " +
                    "custom URI schemes are enabled for the client (see setup guide)."
            ex.type == AuthorizationException.TYPE_OAUTH_AUTHORIZATION_ERROR && ex.error == "access_denied" ->
                "Access was denied on the Google consent screen."
            isNetworkError(ex) ->
                "No connection to Google. Check the internet connection (and on GrapheneOS that FieldTick has the Network permission)."
            else -> "Google sign-in failed: ${ex.errorDescription ?: ex.error ?: ex.message ?: "unknown error"}"
        }
    }
}
