package app.fieldtick.drive.auth

import app.fieldtick.data.secret.AesGcmCipher
import app.fieldtick.data.secret.SecretCipher
import android.net.Uri
import com.google.common.truth.Truth.assertThat
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.GrantTypeValues
import net.openid.appauth.TokenRequest
import net.openid.appauth.TokenResponse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class AuthStateStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val key = softwareKey()

    private fun store(file: File = File(tmp.root, "drive/authstate.bin"), cipher: SecretCipher = AesGcmCipher({ key })) = AuthStateStore(file, cipher)

    private fun signedInState(): AuthState {
        val config = AuthorizationServiceConfiguration(Uri.parse("https://accounts.google.com/o/oauth2/v2/auth"), Uri.parse("https://oauth2.googleapis.com/token"))
        val request = TokenRequest.Builder(config, "123-abc.apps.googleusercontent.com")
            .setGrantType(GrantTypeValues.AUTHORIZATION_CODE)
            .setAuthorizationCode("code")
            .setRedirectUri(Uri.parse("com.googleusercontent.apps.123-abc:/oauth2redirect"))
            .setCodeVerifier("v".repeat(50))
            .build()
        val response = TokenResponse.Builder(request)
            .setTokenType("Bearer")
            .setAccessToken("ya29.access")
            .setRefreshToken("1//refresh-secret")
            .setAccessTokenExpirationTime(System.currentTimeMillis() + 3_600_000)
            .build()
        return AuthState(config).apply { update(response, null as AuthorizationException?) }
    }

    @Test fun roundTripKeepsTokens() {
        val s = store()
        s.save(signedInState())
        val loaded = store().load()!!
        assertThat(loaded.refreshToken).isEqualTo("1//refresh-secret")
        assertThat(loaded.accessToken).isEqualTo("ya29.access")
        assertThat(loaded.authorizationServiceConfiguration!!.tokenEndpoint.toString()).isEqualTo("https://oauth2.googleapis.com/token")
        assertThat(s.exists).isTrue()
    }

    @Test fun fileIsEncrypted() {
        val file = File(tmp.root, "a.bin")
        store(file).save(signedInState())
        val raw = String(file.readBytes(), Charsets.ISO_8859_1)
        assertThat(raw).doesNotContain("refresh-secret")
        assertThat(raw).doesNotContain("ya29")
        assertThat(File(file.path + ".tmp").exists()).isFalse()
    }

    @Test fun missingFileLoadsNull() {
        assertThat(store().load()).isNull()
    }

    @Test fun keyChangeSignsOutAndDeletesFile() {
        val file = File(tmp.root, "b.bin")
        store(file).save(signedInState())
        val other = store(file, AesGcmCipher({ softwareKey() }))
        assertThat(other.load()).isNull()
        assertThat(file.exists()).isFalse()
    }

    @Test fun corruptFileSignsOut() {
        val file = File(tmp.root, "c.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertThat(store(file).load()).isNull()
        assertThat(file.exists()).isFalse()
    }

    @Test fun transientKeystoreFailureKeepsCredentials() {
        val file = File(tmp.root, "d.bin")
        store(file).save(signedInState())
        val broken = object : SecretCipher {
            override fun encrypt(plain: ByteArray) = throw java.security.ProviderException("Keystore busy")
            override fun decrypt(blob: ByteArray) = throw java.security.ProviderException("Keystore busy")
        }
        org.junit.Assert.assertThrows(CredentialStoreUnavailableException::class.java) { store(file, broken).load() }
        assertThat(file.exists()).isTrue()
        assertThat(store(file).load()!!.refreshToken).isEqualTo("1//refresh-secret")
    }

    @Test fun unrecoverableKeyIsPermanentWipesAndDropsTheKey() {
        val file = File(tmp.root, "e.bin")
        store(file).save(signedInState())
        var keyDropped = 0
        val lost = object : SecretCipher {
            override fun encrypt(plain: ByteArray) = throw java.security.UnrecoverableKeyException("Failed to obtain information about key")
            override fun decrypt(blob: ByteArray) = throw java.security.UnrecoverableKeyException("Failed to obtain information about key")
        }
        org.junit.Assert.assertThrows(CredentialsLostException::class.java) { AuthStateStore(file, lost, onKeyLost = { keyDropped++ }).load() }
        assertThat(file.exists()).isFalse()
        assertThat(keyDropped).isEqualTo(1)
        // Also when the Keystore wraps it (ProviderException → UnrecoverableKeyException).
        store(file).save(signedInState())
        val wrapped = object : SecretCipher {
            override fun encrypt(plain: ByteArray) = throw java.security.ProviderException(java.security.UnrecoverableKeyException("gone"))
            override fun decrypt(blob: ByteArray) = throw java.security.ProviderException(java.security.UnrecoverableKeyException("gone"))
        }
        org.junit.Assert.assertThrows(CredentialsLostException::class.java) { AuthStateStore(file, wrapped).load() }
        assertThat(file.exists()).isFalse()
    }

    @Test fun lostKeyOnSaveIsReplacedSoSignInWorksAgain() {
        val file = File(tmp.root, "f.bin")
        var lost = true
        var dropped = 0
        val cipher = object : SecretCipher {
            val inner = AesGcmCipher({ key })
            override fun encrypt(plain: ByteArray) = if (lost) throw java.security.UnrecoverableKeyException("gone") else inner.encrypt(plain)
            override fun decrypt(blob: ByteArray) = inner.decrypt(blob)
        }
        AuthStateStore(file, cipher, onKeyLost = { dropped++; lost = false }).save(signedInState())
        assertThat(dropped).isEqualTo(1)
        assertThat(store(file).load()!!.refreshToken).isEqualTo("1//refresh-secret")
    }

    @Test fun clearDeletes() {
        val s = store()
        s.save(signedInState())
        s.clear()
        assertThat(s.exists).isFalse()
        assertThat(s.load()).isNull()
    }
}
