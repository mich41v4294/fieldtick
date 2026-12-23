package app.fieldtick.drive

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DriveConfigTest {
    @Test fun validClientId() {
        val r = DriveClientConfig.parse(" 1234567890-abc123def.apps.googleusercontent.com ")
        assertThat(r).isInstanceOf(DriveClientConfig.ParseResult.Valid::class.java)
        val c = (r as DriveClientConfig.ParseResult.Valid).config
        assertThat(c.clientId).isEqualTo("1234567890-abc123def.apps.googleusercontent.com")
        assertThat(c.redirectScheme).isEqualTo("com.googleusercontent.apps.1234567890-abc123def")
    }

    @Test fun emptyIsNotConfigured() {
        val r = DriveClientConfig.parse("")
        assertThat(r).isInstanceOf(DriveClientConfig.ParseResult.Invalid::class.java)
        assertThat((r as DriveClientConfig.ParseResult.Invalid).reason).contains("local.properties")
        assertThat(DriveClientConfig.parse(null)).isInstanceOf(DriveClientConfig.ParseResult.Invalid::class.java)
        assertThat(DriveClientConfig.schemeFor("")).isEqualTo(DriveConfig.UNCONFIGURED_SCHEME)
    }

    @Test fun malformedIsRejected() {
        for (bad in listOf("abc", "123.apps.googleusercontent.com.evil", "a b.apps.googleusercontent.com", ".apps.googleusercontent.com", "x/y.apps.googleusercontent.com")) {
            assertThat(DriveClientConfig.parse(bad)).isInstanceOf(DriveClientConfig.ParseResult.Invalid::class.java)
        }
    }

    @Test fun scopesAreNonSensitive() {
        assertThat(DriveConfig.SCOPES).containsExactly("openid", "email", "https://www.googleapis.com/auth/drive.file")
    }

    @Test fun guidePlaceholdersFilled() {
        val out = DriveSetupGuide.fill("pkg {{PACKAGE}} uri {{REDIRECT}} {{PACKAGE}}", "app.fieldtick", "s:/oauth2redirect")
        assertThat(out).isEqualTo("pkg app.fieldtick uri s:/oauth2redirect app.fieldtick")
    }
}
