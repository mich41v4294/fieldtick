package app.fieldtick.data.backup

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.T0
import app.fieldtick.data.TestGraph
import app.fieldtick.data.OutingArchiveJson
import app.fieldtick.data.coverage.PlanParams
import app.fieldtick.data.settings.AppSettingsJson
import app.fieldtick.model.AppSettings
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.settings.SettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/**
 * Seeded randomized robustness tests for what the restore path reads from a file the user picked: damaged and hostile backup
 * archives must end in [BackupException] / [IOException] (the UI maps both to a message), leave nothing staged, and never hang
 * or exhaust the heap. Also the small text codecs that decode peer-supplied strings.
 */
@RunWith(RobolectricTestRunner::class)
class BackupRestoreRobustnessTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val scopes = mutableListOf<CoroutineScope>()

    @After fun tearDown() = scopes.forEach { it.cancel() }

    private fun source(g: TestGraph): BackupSource {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val s = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(ctx.filesDir, "rb.preferences_pb") }, null)
        return BackupSource(ctx, g.db, s, g.files, Dispatchers.IO) { T0 }
    }

    private fun zip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z -> for ((n, b) in entries) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        return bos.toByteArray()
    }

    private val manifest = """{"format":1,"createdAt":1,"dbVersion":1,"sessions":0,"finds":0,"rockMeasurements":0,"spectra":0,"photos":0}""".toByteArray()

    private fun mutate(rnd: Random, src: ByteArray): ByteArray {
        var b = src.copyOf()
        repeat(rnd.nextInt(1, 6)) {
            when (rnd.nextInt(5)) {
                0 -> if (b.isNotEmpty()) { val i = rnd.nextInt(b.size); b[i] = (b[i].toInt() xor (1 shl rnd.nextInt(8))).toByte() }
                1 -> b = b.copyOf(rnd.nextInt(b.size + 1))
                2 -> if (b.size > 4) { val i = rnd.nextInt(b.size - 4); for (k in 0 until 4) b[i + k] = 0xFF.toByte() }
                3 -> if (b.isNotEmpty()) b[rnd.nextInt(b.size)] = 0
                else -> b += b.copyOf(minOf(b.size, rnd.nextInt(1, 64)))
            }
        }
        return b
    }

    private fun stage(src: BackupSource, bytes: ByteArray) {
        val start = System.nanoTime()
        try {
            runBlocking { src.stageRestore(ByteArrayInputStream(bytes)) }
            src.cancelPendingRestore()
        } catch (_: BackupException) {
        } catch (_: IOException) {
        }
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(10_000)
        assertThat(PendingRestore.isPending(ctx)).isFalse()
    }

    @Test fun damagedAndHostileArchives() = runBlocking<Unit> {
        val g = TestGraph(db = FieldTickDatabase.build(ctx, "robust.db"))
        try {
            val src = source(g)
            val rnd = Random(11)
            val valid = zip(listOf("manifest.json" to manifest, "database/fieldtick.db" to ByteArray(300) { it.toByte() }, "settings.json" to "{}".toByteArray(), "photos/a.jpg" to ByteArray(50)))
            stage(src, ByteArray(0))
            stage(src, valid)
            repeat(150) { stage(src, mutate(rnd, valid)) }
            repeat(40) { stage(src, ByteArray(rnd.nextInt(0, 3000)) { rnd.nextInt().toByte() }) }
            for (m in listOf("", "{", "[]", "null", "{\"format\":\"x\"}", "{\"format\":1}", "{\"format\":1,\"dbVersion\":\"a\"}", "{\"format\":99999999999999999999,\"dbVersion\":1}", "[".repeat(100_000))) {
                stage(src, zip(listOf("manifest.json" to m.toByteArray(), "database/fieldtick.db" to ByteArray(10))))
            }
            for (n in listOf("../x", "photos/../../x", "/abs", "photos/a\u0000b", "map-layers/..", "photos/" + "a".repeat(65_000))) {
                stage(src, zip(listOf("manifest.json" to manifest, n to byteArrayOf(1))))
            }
        } finally {
            g.close()
        }
    }

    @Test fun manifestParserRejectsNonObjectsWithAnException() {
        val rnd = Random(12)
        repeat(2_000) {
            val text = String(CharArray(rnd.nextInt(0, 200)) { "{}[]\":,0123456789truefalsn\\ ".random(rnd) })
            try { BackupSource.parseManifest(text) } catch (_: Exception) {}
        }
    }

    @Test fun planParamsDecodeNeverThrows() {
        val rnd = Random(13)
        repeat(5_000) {
            val text = String(CharArray(rnd.nextInt(0, 300)) { "n=eta m c p \n\r=\u0000\uD800\u202E9".random(rnd) })
            val p = PlanParams.decode(text)
            p.encode()
        }
        PlanParams.decode("eta=99999999999999999999\nn=" + "x".repeat(1_000_000)).encode()
    }

    private fun mutateText(rnd: Random, src: String): String {
        val sb = StringBuilder(src)
        repeat(rnd.nextInt(1, 8)) {
            when (rnd.nextInt(5)) {
                0 -> if (sb.isNotEmpty()) sb.setCharAt(rnd.nextInt(sb.length), "{}[]\":,0-9eE.tfn\\".random(rnd))
                1 -> if (sb.isNotEmpty()) sb.deleteCharAt(rnd.nextInt(sb.length))
                2 -> sb.setLength(rnd.nextInt(sb.length + 1))
                3 -> sb.insert(rnd.nextInt(sb.length + 1), listOf("1e999", "-1e999", "NaN", "99999999999999999999", "\"\\u0000\"", "null", "[]", "{}")[rnd.nextInt(8)])
                else -> sb.append(sb.toString().take(rnd.nextInt(1, 200)))
            }
        }
        return sb.toString()
    }

    /** A settings file a stranger sends: decode answers or throws the documented IllegalArgumentException, even when nested a million deep. */
    @Test fun appSettingsDecodeEndsInTypedFailure() {
        val rnd = Random(14)
        val valid = AppSettingsJson.encode(AppSettings(), 1L, "1.0")
        AppSettingsJson.decode(valid)
        fun tryDecode(text: String) {
            AppSettingsJson.matches(text)
            try { AppSettingsJson.decode(text) } catch (_: IllegalArgumentException) {}
        }
        repeat(1_500) { tryDecode(mutateText(rnd, valid)) }
        for (deep in listOf("[", "{\"a\":", "{\"schema\":\"fieldtick.app-settings\",\"settings\":{\"alarm\":")) tryDecode(deep.repeat(200_000))
        tryDecode("{\"schema\":\"fieldtick.app-settings\",\"version\":1,\"settings\":" + "{\"a\":".repeat(40_000))
    }

    @Test fun outingArchiveDecodeFailsCleanlyOrDecodes() {
        val rnd = Random(15)
        val valid = """{"outing":"o","group":"g","start":1,"members":[{"k":"m","n":"x"}],"finds":[],"tracks":[],"coverage":[]}"""
        OutingArchiveJson.decode(valid)
        repeat(1_500) { try { OutingArchiveJson.decode(mutateText(rnd, valid)) } catch (_: Exception) {} }
        try { OutingArchiveJson.decode("[".repeat(200_000)) } catch (_: Exception) {}
    }

    /** org.json also accepts single-quoted strings and comments, which a string-aware bracket count would misread. */
    @Test fun lenientSyntaxCannotHideNestingFromTheGuard() {
        val hostile = listOf("['\"'," + "[".repeat(200_000), "[/*\"*/" + "[".repeat(200_000), "{'a':" + "{'a':".repeat(100_000), "#\n" + "[".repeat(200_000))
        for (h in hostile) {
            try { BackupSource.parseManifest(h); error("accepted") } catch (_: IllegalArgumentException) {} catch (_: org.json.JSONException) {}
            try { AppSettingsJson.decode(h); error("accepted") } catch (_: IllegalArgumentException) {}
            try { OutingArchiveJson.decode(h); error("accepted") } catch (_: IllegalArgumentException) {} catch (_: org.json.JSONException) {}
        }
    }

    /** Brackets inside a string value (a find called "[[[[") are data, not nesting. */
    @Test fun bracketsInStringsAreNotCountedAsNesting() {
        val json = """{"outing":"o","group":"g","start":1,"members":[{"k":"m","n":"[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[ \" [[[["}],"finds":[],"tracks":[],"coverage":[]}"""
        assertThat(OutingArchiveJson.decode(json).members.single().name).startsWith("[[[[")
    }
}
