package app.fieldtick.data.group

import app.fieldtick.data.secret.SecretCipher
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import javax.crypto.AEADBadTagException

/**
 * Group and outing symmetric keys, one file per (group, scope, generation):
 * `<dir>/<groupHex>/<scope>.<gen>.key`, each encrypted with [cipher] (AES-256-GCM under an Android Keystore key,
 * see [app.fieldtick.data.secret.AesGcmCipher]). [dir] must be `noBackupFilesDir/group-keys`, which is excluded from
 * cloud backup, device transfer and FieldTick's own backup zips.
 *
 * The plaintext also names the file's group, scope and generation, so a file copied over another one is
 * rejected. Writes are atomic (temporary file, fsync, rename): a power cut leaves the old or the new key, never half.
 */
class GroupKeyFiles(val dir: File, private val cipher: SecretCipher) {
    @Synchronized
    fun save(group: String, scope: String, gen: Int, key: ByteArray) {
        val target = file(group, scope, gen)
        target.parentFile!!.let { if (!it.isDirectory && !it.mkdirs() && !it.isDirectory) throw IOException("Cannot create $it") }
        val blob = cipher.encrypt(frame(group, scope, gen, key))
        val tmp = File(target.parentFile, target.name + ".tmp")
        FileOutputStream(tmp).use { out -> out.write(blob); out.flush(); out.fd.sync() }
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw IOException("Cannot move key into place: $target")
        }
    }

    /** null when absent, corrupt or made with a lost Keystore key. Other Keystore failures propagate. */
    @Synchronized
    fun load(group: String, scope: String, gen: Int): ByteArray? {
        val f = file(group, scope, gen)
        if (!f.isFile) return null
        return try {
            unframe(cipher.decrypt(f.readBytes()), group, scope, gen)
        } catch (e: AEADBadTagException) {
            null
        }
    }

    @Synchronized
    fun gens(group: String, scope: String): List<Int> {
        checkId(group); checkId(scope)
        val prefix = "$scope."
        return File(dir, group).listFiles().orEmpty()
            .filter { it.name.startsWith(prefix) && it.name.endsWith(SUFFIX) }
            .mapNotNull { it.name.removePrefix(prefix).removeSuffix(SUFFIX).toIntOrNull() }
            .sorted()
    }

    @Synchronized
    fun deleteScope(group: String, scope: String) {
        checkId(group); checkId(scope)
        File(dir, group).listFiles().orEmpty().filter { it.name.startsWith("$scope.") }.forEach { it.delete() }
    }

    @Synchronized
    fun deleteGroup(group: String) {
        checkId(group)
        File(dir, group).deleteRecursively()
    }

    @Synchronized
    fun deleteAll() {
        dir.deleteRecursively()
    }

    private fun file(group: String, scope: String, gen: Int): File {
        checkId(group); checkId(scope)
        require(gen >= 0) { "bad generation" }
        return File(File(dir, group), "$scope.$gen$SUFFIX")
    }

    private fun frame(group: String, scope: String, gen: Int, key: ByteArray): ByteArray {
        val header = "$group|$scope|$gen".toByteArray(StandardCharsets.US_ASCII)
        return ByteBuffer.allocate(2 + header.size + key.size).putShort(header.size.toShort()).put(header).put(key).array()
    }

    private fun unframe(plain: ByteArray, group: String, scope: String, gen: Int): ByteArray {
        if (plain.size < 2) throw AEADBadTagException("Corrupt key file")
        val n = ByteBuffer.wrap(plain).short.toInt() and 0xFFFF
        if (plain.size < 2 + n) throw AEADBadTagException("Corrupt key file")
        val header = String(plain, 2, n, StandardCharsets.US_ASCII)
        if (header != "$group|$scope|$gen") throw AEADBadTagException("Key file belongs to another scope")
        return plain.copyOfRange(2 + n, plain.size)
    }

    private fun checkId(id: String) = require(id.isNotEmpty() && id.all { it in '0'..'9' || it in 'a'..'f' }) { "bad id" }

    private companion object {
        const val SUFFIX = ".key"
    }
}
