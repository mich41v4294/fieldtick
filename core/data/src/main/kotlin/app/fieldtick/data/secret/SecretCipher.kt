package app.fieldtick.data.secret

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import javax.crypto.AEADBadTagException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts small secrets (the serialized OAuth AuthState). */
interface SecretCipher {
    fun encrypt(plain: ByteArray): ByteArray

    /**
     * Throws [AEADBadTagException] if the blob is corrupt or was made with another key; other
     * [GeneralSecurityException]s / [java.security.ProviderException] mean the key store had a problem.
     */
    fun decrypt(blob: ByteArray): ByteArray
}

/** Supplies the AES key. Production: Android Keystore; tests: a software key. */
fun interface SecretKeyProvider {
    fun key(): SecretKey
}

/**
 * AES-256-GCM with a random 96-bit IV. Blob layout: `version(1) | ivLen(1) | iv | ciphertext+tag`.
 * [aad] binds the blob to its purpose so it can't be swapped for another encrypted file.
 */
class AesGcmCipher(private val keys: SecretKeyProvider, private val aad: ByteArray = DEFAULT_AAD) : SecretCipher {
    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // Keystore keys generate their own IV (caller-provided IVs are refused by default).
        cipher.init(Cipher.ENCRYPT_MODE, keys.key())
        cipher.updateAAD(aad)
        val iv = cipher.iv
        val ct = cipher.doFinal(plain)
        return ByteBuffer.allocate(2 + iv.size + ct.size).put(VERSION).put(iv.size.toByte()).put(iv).put(ct).array()
    }

    override fun decrypt(blob: ByteArray): ByteArray {
        // Format problems are reported like a failed tag check: the blob is unusable, not the Keystore.
        if (blob.size < 2 + 12 + 16 || blob[0] != VERSION) throw AEADBadTagException("Unknown secret format")
        val ivLen = blob[1].toInt() and 0xFF
        if (ivLen !in 12..16 || blob.size < 2 + ivLen + 16) throw AEADBadTagException("Corrupt secret")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, keys.key(), GCMParameterSpec(TAG_BITS, blob, 2, ivLen))
        cipher.updateAAD(aad)
        return cipher.doFinal(blob, 2 + ivLen, blob.size - 2 - ivLen)
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val VERSION: Byte = 1
        val DEFAULT_AAD = "fieldtick-drive-authstate".toByteArray()
    }
}

/**
 * A non-exportable AES-256 key in the Android Keystore (TEE/StrongBox-backed on Pixels).
 * No user-authentication requirement: backups must run unattended at night.
 */
class AndroidKeystoreKeyProvider(private val alias: String = DEFAULT_ALIAS) : SecretKeyProvider {
    @Volatile private var cached: SecretKey? = null

    override fun key(): SecretKey = cached ?: synchronized(this) {
        cached ?: loadOrCreate().also { cached = it }
    }

    /** Deletes the key (after which old blobs can never be decrypted). */
    fun delete() = synchronized(this) {
        cached = null
        runCatching { KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(alias) }
    }

    private fun loadOrCreate(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val DEFAULT_ALIAS = "fieldtick_drive_authstate_v1"
    }
}
