package app.fieldtick.wear

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import android.content.Context
import android.util.Base64
import app.fieldtick.adb.AdbCrypto
import app.fieldtick.adb.AdbKeyRing

/**
 * The phone's ADB identity (RSA key + self-signed certificate), generated on first use and kept in
 * app-private SharedPreferences — the same trust model as the platform's own `adbkey` file in a
 * home directory. Not in the Android Keystore: Wireless debugging authenticates the client by a TLS
 * certificate whose private key signs the handshake inside the TLS stack, and a non-exportable
 * Keystore key cannot be used for that without a custom signing layer. The app disables backups
 * (`allowBackup=false`), so the key never leaves the device through them.
 */
internal class WatchAdbKeys(context: Context) {
    private val prefs = SharedPreferencesKeyValueStore.open(context, PrefsFiles.WATCH_ADB_IDENTITY)

    /** Blocking on first use (RSA-2048 generation takes a moment): call off the main thread. */
    @Synchronized
    fun keyRing(): AdbKeyRing {
        val key = prefs.getString(KEY_PKCS8)
        val cert = prefs.getString(KEY_CERT)
        if (key != null && cert != null) {
            runCatching {
                return AdbKeyRing.fromPkcs8AndDer(Base64.decode(key, Base64.NO_WRAP), Base64.decode(cert, Base64.NO_WRAP))
            }
            // Unreadable persisted key: fall through and replace it (the watch will need a fresh pairing).
        }
        val fresh = AdbKeyRing.generate()
        prefs.edit {
            putString(KEY_PKCS8, Base64.encodeToString(AdbCrypto.encodePrivateKey(fresh.privateKey), Base64.NO_WRAP))
            putString(KEY_CERT, Base64.encodeToString(fresh.certificateDer, Base64.NO_WRAP))
        }
        return fresh
    }

    private companion object {
        const val KEY_PKCS8 = "pkcs8"
        const val KEY_CERT = "cert_der"
    }
}
