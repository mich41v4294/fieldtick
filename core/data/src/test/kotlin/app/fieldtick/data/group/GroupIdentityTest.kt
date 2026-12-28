package app.fieldtick.data.group

import app.fieldtick.data.secret.AesGcmCipher
import app.fieldtick.data.secret.softwareKey
import app.fieldtick.group.Identity
import app.fieldtick.group.IdentityKeys
import app.fieldtick.group.JcaGroupCrypto
import app.fieldtick.group.P256
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

class GroupIdentityTest {
    @get:Rule val tmp = TemporaryFolder()
    private val key = softwareKey()
    private val cipher = AesGcmCipher({ key })

    private class FakeBackend(var existsNow: Boolean = false, val failCreate: Boolean = false) : IdentityBackend {
        var creates = 0; var wipes = 0
        private val keys = lazy { SoftwareFileIdentityBackend(File.createTempFile("fake-id", ".bin").also { it.delete() }, AesGcmCipher({ softwareKey() })).create() }
        override fun exists() = existsNow
        override fun load(): IdentityKeys? = if (existsNow) keys.value else null
        override fun create(): IdentityKeys { creates++; if (failCreate) throw java.security.ProviderException("AGREE_KEY refused"); existsNow = true; return keys.value }
        override fun wipe() { wipes++; existsNow = false }
    }

    @Test fun publicKeyEncodingIsTheUncompressedPoint() {
        val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val enc = encodePublic(kp.public)
        assertThat(enc).hasLength(65)
        assertThat(enc[0].toInt()).isEqualTo(4)
        assertThat(P256.encode(P256.decode(enc)!! as ECPublicKey)).isEqualTo(enc)
    }

    @Test fun softwareIdentityPersistsAndWorksWithTheCrypto() {
        val file = File(tmp.root, "identity/identity.bin")
        val backend = SoftwareFileIdentityBackend(file, cipher)
        assertThat(backend.exists()).isFalse()
        val a = backend.create()
        // Stored encrypted: neither public key appears in the file (random ciphertext can contain any short text such as "EC").
        val stored = file.readBytes()
        assertThat(stored.containsSequence(a.signPub)).isFalse(); assertThat(stored.containsSequence(a.agreePub)).isFalse()
        val b = SoftwareFileIdentityBackend(file, cipher).load()!!
        assertThat(b.signPub).isEqualTo(a.signPub); assertThat(b.agreePub).isEqualTo(a.agreePub)
        val crypto = JcaGroupCrypto(b)
        val sig = crypto.sign("hello".toByteArray())
        assertThat(crypto.verify(a.signPub, "hello".toByteArray(), sig)).isTrue()
        // ECDH both ways gives the same secret
        val peer = JcaGroupCrypto(SoftwareFileIdentityBackend(File(tmp.root, "p.bin"), cipher).create())
        assertThat(crypto.agree(peer.identity().agreePub)).isEqualTo(peer.agree(crypto.identity().agreePub))
        assertThat(Identity(a.signPub, a.agreePub).memberId).isEqualTo(crypto.identity().memberId)
        backend.wipe()
        assertThat(file.exists()).isFalse()
    }

    @Test fun otherKeyCannotReadTheIdentityFile() {
        val file = File(tmp.root, "i.bin")
        SoftwareFileIdentityBackend(file, cipher).create()
        assertThrows(GeneralSecurityException::class.java) { SoftwareFileIdentityBackend(file, AesGcmCipher({ softwareKey() })).load() }
    }

    @Test fun holderPrefersPrimaryAndFallsBackOnlyWhenCreationFails() {
        val primary = FakeBackend(); val fallback = FakeBackend()
        val h = IdentityKeyHolder(primary, fallback)
        h.keys(); h.keys()
        assertThat(primary.creates).isEqualTo(1); assertThat(fallback.creates).isEqualTo(0)

        val refused = FakeBackend(failCreate = true); val fb = FakeBackend()
        val h2 = IdentityKeyHolder(refused, fb)
        h2.keys()
        assertThat(fb.creates).isEqualTo(1)
        assertThat(refused.wipes).isEqualTo(1) // half-created primary dropped
        // sticky: a later process sees the fallback and never touches the primary
        val h3 = IdentityKeyHolder(refused, fb)
        h3.keys()
        assertThat(refused.creates).isEqualTo(1)
    }

    @Test fun existingPrimaryThatCannotBeLoadedIsAnErrorNotASilentSwitch() {
        val primary = object : IdentityBackend {
            override fun exists() = true
            override fun load(): IdentityKeys? = null
            override fun create(): IdentityKeys = error("no")
            override fun wipe() {}
        }
        val fb = FakeBackend()
        assertThrows(IllegalStateException::class.java) { IdentityKeyHolder(primary, fb).keys() }
        assertThat(fb.creates).isEqualTo(0)
    }

    @Test fun wipeDeletesBothBackends() {
        val p = FakeBackend(); val f = FakeBackend()
        val h = IdentityKeyHolder(p, f); h.keys()
        h.wipe()
        assertThat(p.existsNow).isFalse(); assertThat(f.wipes).isEqualTo(1)
        assertThat(h.exists()).isFalse()
    }

    @Test fun keyFilesRejectSwappedAndCorruptFiles() {
        val keys = GroupKeyFiles(File(tmp.root, "keys"), cipher)
        val g = "00000000000000000000000000000001"; val s1 = "00000000000000000000000000000002"; val s2 = "00000000000000000000000000000003"
        keys.save(g, s1, 0, ByteArray(32) { 1 }); keys.save(g, s2, 0, ByteArray(32) { 2 })
        assertThat(keys.gens(g, s1)).containsExactly(0)
        File(tmp.root, "keys/$g/$s2.0.key").copyTo(File(tmp.root, "keys/$g/$s1.0.key"), overwrite = true)
        assertThat(keys.load(g, s1, 0)).isNull()
        assertThat(keys.load(g, s2, 0)).isEqualTo(ByteArray(32) { 2 })
        File(tmp.root, "keys/$g/$s2.0.key").writeBytes(ByteArray(10))
        assertThat(keys.load(g, s2, 0)).isNull()
        assertThrows(IllegalArgumentException::class.java) { keys.save("../x", s1, 0, ByteArray(1)) }
        assertThat(File(tmp.root, "keys/$g").list()!!.none { it.endsWith(".tmp") }).isTrue()
    }
}

private fun ByteArray.containsSequence(needle: ByteArray): Boolean =
    needle.isNotEmpty() && (0..size - needle.size).any { i -> needle.indices.all { this[i + it] == needle[it] } }
