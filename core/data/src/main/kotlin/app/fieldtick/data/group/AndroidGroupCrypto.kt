package app.fieldtick.data.group

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.secret.AesGcmCipher
import app.fieldtick.data.secret.AndroidKeystoreKeyProvider
import app.fieldtick.data.secret.SecretCipher
import app.fieldtick.group.GroupCrypto
import app.fieldtick.group.IdentityKeys
import app.fieldtick.group.JcaGroupCrypto
import app.fieldtick.group.P256
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.ProviderException
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.KeyAgreement

/*
 * Identity keys of group mode (docs/design/GROUP_MODE.md 1.1 and 2.5).
 *
 * Primary: two Android Keystore EC P-256 key pairs, `fieldtick.group.sign` (ECDSA, SHA-256) and
 * `fieldtick.group.agree` (PURPOSE_AGREE_KEY, ECDH), TEE-backed where the device has one, no StrongBox (too slow).
 * Fallback: if the Keystore refuses to CREATE them (some devices reject AGREE_KEY), a software key pair persisted as
 * AES-GCM-encrypted PKCS8 in `noBackupFilesDir/group-identity/identity.bin` (key: a Keystore AES key). The choice is
 * sticky: once a fallback identity exists it is used; an existing Keystore identity that fails to load is an error,
 * never a silent switch (a different identity would be a different member).
 */

/** One place identity keys can live. */
interface IdentityBackend {
    /** A complete identity is stored here. */
    fun exists(): Boolean

    /** The stored identity; null if none. Throws when it exists but cannot be used. */
    fun load(): IdentityKeys?

    /** Creates and stores a new identity (all or nothing; may throw). */
    fun create(): IdentityKeys

    /** Deletes everything this backend stores. Never throws. */
    fun wipe()
}

/** Chooses between [primary] and [fallback] as described above and caches the result. */
class IdentityKeyHolder(private val primary: IdentityBackend, private val fallback: IdentityBackend) {
    @Volatile private var cached: IdentityKeys? = null

    fun keys(): IdentityKeys = cached ?: synchronized(this) { cached ?: select().also { cached = it } }

    /**
     * True once [keys] loaded (or created) the identity in this process. The start-up guard ([GroupDataGuard.checkOnStart]) must
     * run before that: it may delete the identity, and a cached copy would keep signing with a key that no longer exists.
     */
    val loaded: Boolean get() = cached != null

    private fun select(): IdentityKeys {
        if (fallback.exists()) return fallback.load() ?: error("Fallback group identity unreadable")
        if (primary.exists()) return primary.load() ?: error("Keystore group identity unreadable")
        return try {
            primary.create()
        } catch (e: GeneralSecurityException) {
            useFallback()
        } catch (e: ProviderException) {
            useFallback()
        } catch (e: IllegalStateException) {
            useFallback()
        }
    }

    private fun useFallback(): IdentityKeys {
        primary.wipe() // drop a half-created primary
        return fallback.create()
    }

    fun wipe() = synchronized(this) {
        cached = null
        primary.wipe()
        fallback.wipe()
    }

    fun exists(): Boolean = fallback.exists() || primary.exists()
}

/** Public key as the 65-byte uncompressed point (what the Keystore hands back is an X.509 `ECPublicKey`). */
internal fun encodePublic(key: PublicKey): ByteArray = P256.encode(key as ECPublicKey)

/** [IdentityKeys] over two private keys that sign / agree through their providers (Keystore or software). */
internal class KeyPairIdentityKeys(
    private val signKey: PrivateKey, override val signPub: ByteArray,
    private val agreeKey: PrivateKey, override val agreePub: ByteArray,
    private val agreeProvider: String? = null,
    private val onWipe: () -> Unit = {},
) : IdentityKeys {
    override fun sign(data: ByteArray): ByteArray {
        val s = Signature.getInstance("SHA256withECDSA")
        s.initSign(signKey); s.update(data)
        return P256.derToRaw(s.sign())
    }

    override fun agree(peerAgreePub: ByteArray): ByteArray {
        val peer = P256.decode(peerAgreePub) ?: throw IllegalArgumentException("invalid public key")
        val ka = if (agreeProvider == null) KeyAgreement.getInstance("ECDH") else KeyAgreement.getInstance("ECDH", agreeProvider)
        ka.init(agreeKey); ka.doPhase(peer, true)
        return ka.generateSecret()
    }

    override fun wipe() = onWipe()
}

/** The Android Keystore identity. Not runnable in plain JVM tests (needs the `AndroidKeyStore` provider). */
class KeystoreIdentityBackend(private val signAlias: String = GroupKeyAliases.SIGN, private val agreeAlias: String = GroupKeyAliases.AGREE) : IdentityBackend {
    private fun ks(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    override fun exists(): Boolean = runCatching { ks().let { it.containsAlias(signAlias) && it.containsAlias(agreeAlias) } }.getOrDefault(false)

    override fun load(): IdentityKeys? {
        val k = ks()
        if (!k.containsAlias(signAlias) || !k.containsAlias(agreeAlias)) return null
        val signPriv = k.getKey(signAlias, null) as? PrivateKey ?: return null
        val agreePriv = k.getKey(agreeAlias, null) as? PrivateKey ?: return null
        val signPub = k.getCertificate(signAlias)?.publicKey ?: return null
        val agreePub = k.getCertificate(agreeAlias)?.publicKey ?: return null
        return KeyPairIdentityKeys(signPriv, encodePublic(signPub), agreePriv, encodePublic(agreePub), ANDROID_KEYSTORE, ::wipe)
    }

    override fun create(): IdentityKeys {
        wipe() // never combine a new key with a leftover half
        try {
            val sign = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE).apply {
                initialize(
                    KeyGenParameterSpec.Builder(signAlias, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .build(),
                )
            }.generateKeyPair()
            val agree = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE).apply {
                initialize(
                    KeyGenParameterSpec.Builder(agreeAlias, KeyProperties.PURPOSE_AGREE_KEY)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        .build(),
                )
            }.generateKeyPair()
            return KeyPairIdentityKeys(sign.private, encodePublic(sign.public), agree.private, encodePublic(agree.public), ANDROID_KEYSTORE, ::wipe)
        } catch (e: Exception) {
            wipe()
            throw e
        }
    }

    override fun wipe() {
        runCatching { ks().let { k -> runCatching { k.deleteEntry(signAlias) }; runCatching { k.deleteEntry(agreeAlias) } } }
    }

    private companion object { const val ANDROID_KEYSTORE = "AndroidKeyStore" }
}

/** Software key pairs persisted as one [cipher]-encrypted file. Fully testable on the JVM. */
class SoftwareFileIdentityBackend(private val file: File, private val cipher: SecretCipher) : IdentityBackend {
    override fun exists(): Boolean = file.isFile

    override fun load(): IdentityKeys? {
        if (!file.isFile) return null
        val din = DataInputStream(ByteArrayInputStream(cipher.decrypt(file.readBytes())))
        if (din.readInt() != MAGIC) throw IOException("Unknown identity file")
        fun bytes() = ByteArray(din.readInt().also { require(it in 1..4096) }).also { din.readFully(it) }
        val signPriv = bytes(); val signPub = bytes(); val agreePriv = bytes(); val agreePub = bytes()
        requireNotNull(P256.decode(signPub)); requireNotNull(P256.decode(agreePub))
        val kf = KeyFactory.getInstance("EC")
        return KeyPairIdentityKeys(
            kf.generatePrivate(PKCS8EncodedKeySpec(signPriv)), signPub,
            kf.generatePrivate(PKCS8EncodedKeySpec(agreePriv)), agreePub, null, ::wipe,
        )
    }

    override fun create(): IdentityKeys {
        val sign = gen(); val agree = gen()
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { d ->
            d.writeInt(MAGIC)
            for (b in listOf(sign.private.encoded, encodePublic(sign.public), agree.private.encoded, encodePublic(agree.public))) {
                d.writeInt(b.size); d.write(b)
            }
        }
        file.parentFile?.let { if (!it.isDirectory && !it.mkdirs() && !it.isDirectory) throw IOException("Cannot create $it") }
        val tmp = File(file.path + ".tmp")
        FileOutputStream(tmp).use { o -> o.write(cipher.encrypt(out.toByteArray())); o.flush(); o.fd.sync() }
        if (!tmp.renameTo(file)) { tmp.delete(); throw IOException("Cannot store identity") }
        return KeyPairIdentityKeys(sign.private, encodePublic(sign.public), agree.private, encodePublic(agree.public), null, ::wipe)
    }

    override fun wipe() {
        file.delete(); File(file.path + ".tmp").delete()
    }

    private fun gen(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    private companion object { const val MAGIC = 0x46544944 }
}

private fun fileCipher(aad: String): SecretCipher =
    AesGcmCipher(AndroidKeystoreKeyProvider(GroupKeyAliases.FILE_CIPHER), aad.toByteArray())

/** The identity holder used in production (Keystore with software fallback). */
fun createIdentityKeyHolder(context: Context): IdentityKeyHolder = GroupDirs(context).let { dirs ->
    IdentityKeyHolder(KeystoreIdentityBackend(), SoftwareFileIdentityBackend(File(dirs.identityDir, "identity.bin"), fileCipher("fieldtick-group-identity")))
}

/**
 * [GroupCrypto] for the app: identity in the Keystore (or the documented software fallback), the rest through the JCA.
 * [wipeIdentity][GroupCrypto.wipeIdentity] deletes both aliases and any fallback file without creating keys first.
 */
fun createGroupCrypto(
    context: Context,
    holder: IdentityKeyHolder = createIdentityKeyHolder(context),
    /**
     * Runs before every identity access; the app holds access back there until the start-up check has looked at the identity
     * (it must never block the main thread: the app throws there instead, see `IdentityGate`).
     */
    beforeIdentity: () -> Unit = {},
): GroupCrypto =
    object : JcaGroupCrypto({ beforeIdentity(); holder.keys() }) {
        override fun wipeIdentity() = holder.wipe()
    }

/** Encrypted per-(group, scope, gen) key files in `noBackupFilesDir/group-keys`. */
fun createGroupKeyFiles(context: Context): GroupKeyFiles = GroupKeyFiles(GroupDirs(context).keysDir, fileCipher("fieldtick-group-keys"))

/** The Room-backed store the sync engine uses. */
fun createGroupStore(context: Context, db: FieldTickDatabase): RoomGroupStore =
    RoomGroupStore(db, createGroupKeyFiles(context), GroupDirs(context).blobsDir)
