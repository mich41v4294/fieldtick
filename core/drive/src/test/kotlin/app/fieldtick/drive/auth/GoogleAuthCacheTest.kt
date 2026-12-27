package app.fieldtick.drive.auth

import app.fieldtick.data.secret.AesGcmCipher
import app.fieldtick.data.secret.SecretCipher
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.drive.DriveClientConfig
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.GrantTypeValues
import net.openid.appauth.TokenRequest
import net.openid.appauth.TokenResponse
import okhttp3.OkHttpClient
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class GoogleAuthCacheTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val config = (DriveClientConfig.parse("123-abc.apps.googleusercontent.com") as DriveClientConfig.ParseResult.Valid).config

    private class CountingCipher(private val inner: SecretCipher) : SecretCipher {
        var encrypts = 0
        var decrypts = 0
        override fun encrypt(plain: ByteArray): ByteArray { encrypts++; return inner.encrypt(plain) }
        override fun decrypt(blob: ByteArray): ByteArray { decrypts++; return inner.decrypt(blob) }
    }

    private fun state(expiresAt: Long): AuthState {
        val sc = AuthorizationServiceConfiguration(Uri.parse("https://accounts.google.com/o/oauth2/v2/auth"), Uri.parse("https://oauth2.googleapis.com/token"))
        val req = TokenRequest.Builder(sc, config.clientId).setGrantType(GrantTypeValues.AUTHORIZATION_CODE)
            .setAuthorizationCode("c").setRedirectUri(Uri.parse("${config.redirectScheme}:/oauth2redirect")).setCodeVerifier("v".repeat(50)).build()
        val resp = TokenResponse.Builder(req).setTokenType("Bearer").setAccessToken("ya29.cached").setRefreshToken("1//r")
            .setAccessTokenExpirationTime(expiresAt).build()
        return AuthState(sc).apply { update(resp, null as AuthorizationException?) }
    }

    @Test fun validTokenIsServedFromMemoryWithoutRewriting() = runBlocking<Unit> {
        val key = softwareKey()
        val cipher = CountingCipher(AesGcmCipher({ key }))
        val file = File(tmp.root, "auth.bin")
        val store = AuthStateStore(file, cipher)
        store.save(state(System.currentTimeMillis() + 3_600_000))
        cipher.encrypts = 0
        val auth = GoogleAuth(ctx, config, store, OkHttpClient())
        assertThat(auth.isSignedIn).isTrue() // from file presence, no decrypt
        assertThat(cipher.decrypts).isEqualTo(0)
        assertThat(auth.accessToken()).isEqualTo("ya29.cached")
        assertThat(auth.accessToken()).isEqualTo("ya29.cached")
        assertThat(cipher.decrypts).isEqualTo(1)
        assertThat(cipher.encrypts).isEqualTo(0)
    }

    @Test fun notSignedInWithoutFile() = runBlocking<Unit> {
        val auth = GoogleAuth(ctx, config, AuthStateStore(File(tmp.root, "none.bin"), AesGcmCipher({ softwareKey() })), OkHttpClient())
        assertThat(auth.isSignedIn).isFalse()
        val e = assertThrows(DriveAuthException::class.java) { runBlocking { auth.accessToken() } }
        assertThat(e.signedOut).isTrue()
    }

    @Test fun signOutForgetsState() = runBlocking<Unit> {
        val file = File(tmp.root, "auth.bin")
        val k = softwareKey()
        val store = AuthStateStore(file, AesGcmCipher({ k }))
        store.save(state(System.currentTimeMillis() + 3_600_000))
        // Revocation goes to Google's real endpoint; use a client that fails fast so it is skipped.
        val offline = OkHttpClient.Builder().dns(object : okhttp3.Dns { override fun lookup(hostname: String): List<java.net.InetAddress> = throw java.net.UnknownHostException("offline") }).build()
        val auth = GoogleAuth(ctx, config, store, offline)
        auth.accessToken()
        auth.signOut()
        assertThat(auth.isSignedIn).isFalse()
        assertThat(file.exists()).isFalse()
    }

    @Test fun lostKeySignsOutPermanentlyWithAnExplanation() = runBlocking<Unit> {
        val file = File(tmp.root, "lost.bin")
        AuthStateStore(file, AesGcmCipher({ softwareKey() })).save(state(System.currentTimeMillis() + 3_600_000))
        val lost = object : SecretCipher {
            override fun encrypt(plain: ByteArray) = throw java.security.UnrecoverableKeyException("gone")
            override fun decrypt(blob: ByteArray) = throw java.security.UnrecoverableKeyException("gone")
        }
        val auth = GoogleAuth(ctx, config, AuthStateStore(file, lost), OkHttpClient())
        val e = assertThrows(DriveAuthException::class.java) { runBlocking { auth.accessToken() } }
        assertThat(e.signedOut).isTrue()
        assertThat(e.retryable).isFalse()
        assertThat(e.message).isEqualTo(GoogleAuth.KEY_LOST_MESSAGE)
        assertThat(auth.isSignedIn).isFalse()
        assertThat(file.exists()).isFalse()
    }
}
