package app.fieldtick.data.secret

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Software AES key standing in for the Android Keystore key. */
fun softwareKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

class AesGcmCipherTest {
    private val key = softwareKey()
    private val cipher = AesGcmCipher({ key })

    @Test fun roundTrip() {
        val plain = """{"refreshToken":"1//0g-secret"}""".toByteArray()
        val blob = cipher.encrypt(plain)
        assertThat(cipher.decrypt(blob)).isEqualTo(plain)
        assertThat(String(blob, Charsets.ISO_8859_1)).doesNotContain("secret")
    }

    @Test fun randomIvPerEncryption() {
        val a = cipher.encrypt("x".toByteArray())
        val b = cipher.encrypt("x".toByteArray())
        assertThat(a).isNotEqualTo(b)
    }

    @Test fun tamperingIsDetected() {
        val blob = cipher.encrypt("hello world".toByteArray())
        blob[blob.size - 3] = (blob[blob.size - 3].toInt() xor 1).toByte()
        assertThrows(GeneralSecurityException::class.java) { cipher.decrypt(blob) }
    }

    @Test fun otherKeyFails() {
        val blob = cipher.encrypt("hello".toByteArray())
        val other = AesGcmCipher({ softwareKey() })
        assertThrows(GeneralSecurityException::class.java) { other.decrypt(blob) }
    }

    @Test fun otherPurposeFails() {
        val blob = cipher.encrypt("hello".toByteArray())
        val other = AesGcmCipher({ key }, aad = "something-else".toByteArray())
        assertThrows(GeneralSecurityException::class.java) { other.decrypt(blob) }
    }

    @Test fun garbageIsRejected() {
        assertThrows(GeneralSecurityException::class.java) { cipher.decrypt(ByteArray(5)) }
        assertThrows(GeneralSecurityException::class.java) { cipher.decrypt(ByteArray(64) { 9 }) }
    }
}
