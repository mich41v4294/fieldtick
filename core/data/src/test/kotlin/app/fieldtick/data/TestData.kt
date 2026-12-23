package app.fieldtick.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.storage.FileStore
import app.fieldtick.model.GeoFix
import app.fieldtick.model.Sample
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.io.File

internal const val T0 = 1_766_000_000_000L
internal const val E0 = 5_000_000L

internal fun sample(tS: Double, cps: Double = 20.0, dose: Double = 0.26) = Sample(
    elapsedMs = E0 + (tS * 1000).toLong(),
    wallMs = T0 + (tS * 1000).toLong(),
    cps = cps, cpsErrPct = 10.0, doseRateMicroSvH = dose, doseRateErrPct = 12.0,
)

internal fun fix(tS: Double, northM: Double = 0.0, acc: Float = 4f) = GeoFix(
    wallMs = T0 + (tS * 1000).toLong(),
    elapsedMs = E0 + (tS * 1000).toLong(),
    lat = 49.0 + northM / 111_195.08,
    lon = 17.0,
    accuracyM = acc,
    altitudeM = 300.0,
)

/** Wires repositories around an in-memory (or given) DB, without the process singleton. */
internal class TestGraph(
    val context: Context = ApplicationProvider.getApplicationContext(),
    val db: FieldTickDatabase = FieldTickDatabase.inMemory(ApplicationProvider.getApplicationContext()),
    recorderConfig: RecorderConfig = RecorderConfig(),
    var now: Long = T0,
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val files = FileStore(context)
    val sessions = SessionRepository(db, files, scope, Dispatchers.IO, recorderConfig) { now }
    val finds = FindRepository(db, files, Dispatchers.IO) { now }
    val rocks = RockRepository(db, Dispatchers.IO)
    val spectra = SpectrumRepository(db, Dispatchers.IO)

    fun photo(name: String = "find", bytes: ByteArray = byteArrayOf(1, 2, 3)): File =
        files.newPhotoFile(name).also { it.writeBytes(bytes) }

    fun close() {
        scope.cancel()
        db.close()
    }
}

internal suspend fun eventually(timeoutMs: Long = 5_000, check: suspend () -> Boolean) {
    withTimeout(timeoutMs) { while (!check()) delay(10) }
}
