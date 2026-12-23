package app.fieldtick.drive.auth

import com.google.common.truth.Truth.assertThat
import net.openid.appauth.AuthorizationException
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GoogleAuthErrorsTest {
    private fun tokenError(error: String) =
        AuthorizationException(AuthorizationException.TYPE_OAUTH_TOKEN_ERROR, 2002, error, "desc", null, null)

    @Test fun invalidGrantMeansSignedOut() {
        val e = tokenError("invalid_grant")
        assertThat(GoogleAuth.classify(e)).isEqualTo(GoogleAuth.AuthErrorKind.GRANT_INVALID)
        assertThat(GoogleAuth.describe(e)).contains("In production")
    }

    @Test fun invalidClientExplainsSetup() {
        val e = tokenError("invalid_client")
        assertThat(GoogleAuth.classify(e)).isEqualTo(GoogleAuth.AuthErrorKind.GRANT_INVALID)
        assertThat(GoogleAuth.describe(e)).contains("SHA-1")
    }

    @Test fun networkErrorIsTransient() {
        val e = AuthorizationException.GeneralErrors.NETWORK_ERROR
        assertThat(GoogleAuth.classify(e)).isEqualTo(GoogleAuth.AuthErrorKind.TRANSIENT)
        assertThat(GoogleAuth.describe(e)).contains("Network permission")
    }

    @Test fun cancelledFlow() {
        assertThat(GoogleAuth.classify(AuthorizationException.GeneralErrors.USER_CANCELED_AUTH_FLOW)).isEqualTo(GoogleAuth.AuthErrorKind.OTHER)
    }
}
