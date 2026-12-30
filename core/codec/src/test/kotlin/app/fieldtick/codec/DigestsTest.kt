package app.fieldtick.codec

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DigestsTest {
    @Test fun sha256KnownVectors() {
        assertThat(Digests.sha256Hex("abc")).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        assertThat(Digests.sha256Hex(ByteArray(0))).isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
    }

    @Test fun sha1KnownVector() {
        assertThat(Digests.sha1Hex("abc")).isEqualTo("a9993e364706816aba3e25717850c26c9cd0d89d")
    }

    @Test fun partsAreConcatenated() {
        val whole = Digests.sha256(byteArrayOf(1, 2, 3, 4))
        assertThat(Digests.sha256(byteArrayOf(1, 2), byteArrayOf(3, 4))).isEqualTo(whole)
        assertThat(Hex.encode(whole)).isEqualTo("9f64a747e1b97f131fabb6b447296c9b6f0201e79fb3c5356e6c77e89b6a806a")
    }
}
