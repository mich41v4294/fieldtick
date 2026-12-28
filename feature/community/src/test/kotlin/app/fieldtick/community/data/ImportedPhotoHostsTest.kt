package app.fieldtick.community.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which photo addresses of an imported file the loader may fetch (only on opening a point; https only). */
class ImportedPhotoHostsTest {
    @Test fun anyHttpsHostButNothingElse() {
        assertThat(CachingImageLoader.allowedAnyHttps("https://photos.example.cz/get.php?id=1&type=photo")).isTrue()
        assertThat(CachingImageLoader.allowedAnyHttps("HTTPS://Example.org/a.jpg")).isTrue()
        // No cleartext (the app's network policy forbids it), no other schemes, no user info that hides the real host.
        assertThat(CachingImageLoader.allowedAnyHttps("http://example.org/a.jpg")).isFalse()
        assertThat(CachingImageLoader.allowedAnyHttps("file:///sdcard/a.jpg")).isFalse()
        assertThat(CachingImageLoader.allowedAnyHttps("content://media/1")).isFalse()
        assertThat(CachingImageLoader.allowedAnyHttps("javascript:alert(1)")).isFalse()
        assertThat(CachingImageLoader.allowedAnyHttps("https://user@evil.example/a.jpg")).isFalse()
        assertThat(CachingImageLoader.allowedAnyHttps("https:///nohost")).isFalse()
        // The registered-source rule is unchanged: only the listed hosts.
        assertThat(CachingImageLoader.allowed("https://app.example.cz/a.jpg", setOf("zhavamista.cz"))).isFalse()
    }
}
