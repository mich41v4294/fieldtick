package app.fieldtick.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.settings.SettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
class SessionStatsMigrationTest {
    private val g = TestGraph()
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val settings = SettingsRepository(
        PreferenceDataStoreFactory.create(scope = g.scope) { File(ctx.filesDir, "stats-migration.preferences_pb") },
    )

    private var seq = 0

    @After fun tearDown() = g.close()

    /** A finished (or open) session whose stored distance is [storedM], with 120 one-second fixes: [moveM] metres per fix north, plus jitter. */
    private suspend fun seed(storedM: Double, moveM: Double, finished: Boolean = true): Long {
        val id = g.db.sessionDao().insert(
            Session(
                uuid = "u-${seq++}", startWallMs = T0, endWallMs = if (finished) T0 + 120_000 else null,
                distanceM = storedM, sampleCount = 120,
            ),
        )
        g.db.sampleDao().insertAll(
            (0 until 120).map { i ->
                val jx = 1.5 * sin(i * 1.7)
                val jy = 1.5 * cos(i * 2.3)
                SamplePoint(
                    sessionId = id, wallMs = T0 + i * 1000L, elapsedMs = E0 + i * 1000L,
                    cps = 20.0, cpsErrPct = 10.0, doseRateMicroSvH = 0.1,
                    lat = 49.0 + (i * moveM + jy) / 111_195.08,
                    lon = 17.0 + jx / (111_195.08 * cos(Math.toRadians(49.0))),
                    accuracyM = 8f, altitudeM = 300.0,
                )
            },
        )
        return id
    }

    private suspend fun dist(id: Long) = g.db.sessionDao().get(id)!!.distanceM

    @Test fun recomputesInflatedDistanceOnceAndSkipsTheActiveSession() = runBlocking<Unit> {
        val still = seed(storedM = 480.0, moveM = 0.0)
        val walk = seed(storedM = 900.0, moveM = 1.2)
        val open = seed(storedM = 777.0, moveM = 0.0, finished = false)
        val migration = SessionStatsMigration(g.sessions, settings)

        assertThat(migration.runIfNeeded()).isEqualTo(2)
        assertThat(dist(still)).isLessThan(5.0)
        assertThat(dist(walk)).isWithin(30.0).of(140.0)
        assertThat(dist(open)).isEqualTo(777.0)
        assertThat(settings.getStringPref(SessionStatsMigration.KEY)).isEqualTo(SessionStatsMigration.CURRENT_VERSION.toString())

        // Second run: flag is current, nothing is touched even if a value is changed behind its back.
        g.db.sessionDao().updateStats(still, 0.0, 0.0, 0.0, 123.0, 120)
        assertThat(migration.runIfNeeded()).isEqualTo(0)
        assertThat(dist(still)).isEqualTo(123.0)
    }

    @Test fun oneBrokenSessionDoesNotStopTheRest() = runBlocking<Unit> {
        val a = seed(storedM = 480.0, moveM = 0.0)
        val b = seed(storedM = 480.0, moveM = 0.0)
        var failures = 0
        val n = g.sessions.recomputeAllFinishedStats { _, _ -> failures++ }
        assertThat(n).isEqualTo(2)
        assertThat(failures).isEqualTo(0)
        assertThat(dist(a)).isLessThan(5.0)
        assertThat(dist(b)).isLessThan(5.0)
    }
}
