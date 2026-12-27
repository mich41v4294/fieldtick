package app.fieldtick.location

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class LocationTrackerTest {
    private lateinit var app: Application
    private lateinit var lm: LocationManager

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        shadowOf(lm).setLocationEnabled(true)
        shadowOf(lm).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
    }

    private fun location(lat: Double, lon: Double, acc: Float, provider: String = LocationManager.GPS_PROVIDER) =
        Location(provider).apply {
            latitude = lat; longitude = lon; accuracy = acc
            time = System.currentTimeMillis()
            elapsedRealtimeNanos = TimeUnit.MILLISECONDS.toNanos(SystemClock.elapsedRealtime())
            altitude = 412.0
        }

    @Test fun `toGeoFix maps clocks and optional fields`() {
        val l = Location("gps").apply {
            latitude = 49.1; longitude = 16.2; accuracy = 3f; time = 123_456L
            elapsedRealtimeNanos = 7_000_000_000L; speed = 1.5f
        }
        val f = l.toGeoFix()
        assertThat(f.elapsedMs).isEqualTo(7_000L)
        assertThat(f.wallMs).isEqualTo(123_456L)
        assertThat(f.speedMps).isEqualTo(1.5f)
        assertThat(f.altitudeM).isNull()
        assertThat(f.bearingDeg).isNull()
        assertThat(Location("gps").toGeoFix().accuracyM).isEqualTo(UNKNOWN_ACCURACY_M)
    }

    @Test fun `without permission reports NoPermission and does not throw`() = runTest(UnconfinedTestDispatcher()) {
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val tracker = LocationTracker(app, callbackExecutor = { it.run() })
        val job = launch { tracker.fixes().collect {} }
        runCurrent()
        assertThat(tracker.availability.value).isEqualTo(LocationAvailability.NoPermission)
        assertThat(tracker.lastKnownFix()).isNull()
        job.cancel()
    }

    @Test fun `delivers fixes and availability`() = runTest(UnconfinedTestDispatcher()) {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val tracker = LocationTracker(app, callbackExecutor = { it.run() })
        assertThat(tracker.providers()).contains(LocationManager.GPS_PROVIDER)
        val received = mutableListOf<app.fieldtick.model.GeoFix>()
        val job = launch { tracker.fixes().collect { received += it } }
        runCurrent()
        assertThat(tracker.availability.value).isInstanceOf(LocationAvailability.WaitingForFix::class.java)

        SystemClock.setCurrentTimeMillis(SystemClock.elapsedRealtime() + 1_000)
        shadowOf(lm).simulateLocation(location(50.0, 14.0, 4f))
        advanceTimeBy(1_100); runCurrent()
        assertThat(received).hasSize(1)
        assertThat(received[0].altitudeM).isEqualTo(412.0)
        assertThat(tracker.lastFix.value).isEqualTo(received[0])
        val avail = tracker.availability.value
        assertThat(avail).isInstanceOf(LocationAvailability.Ok::class.java)
        assertThat((avail as LocationAvailability.Ok).accuracyM).isEqualTo(4f)
        assertThat(tracker.lastKnownFix()).isNotNull()

        job.cancel(); runCurrent()
        assertThat(tracker.availability.value).isEqualTo(LocationAvailability.Idle)
    }

    @Test fun `one collector leaving does not report Idle while another still tracks`() = runTest(UnconfinedTestDispatcher()) {
        // The survey and the map collect at the same time; the map closing must not flip the survey's GPS to "off".
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val tracker = LocationTracker(app, callbackExecutor = { it.run() })
        val survey = launch { tracker.fixes().collect {} }
        val map = launch { tracker.fixes().collect {} }
        runCurrent()
        assertThat(tracker.availability.value).isInstanceOf(LocationAvailability.WaitingForFix::class.java)
        map.cancel(); runCurrent()
        assertThat(tracker.availability.value).isInstanceOf(LocationAvailability.WaitingForFix::class.java)
        survey.cancel(); runCurrent()
        assertThat(tracker.availability.value).isEqualTo(LocationAvailability.Idle)
    }

    @Test fun `a collector cancelled while waiting for the permission reports Idle`() = runTest(UnconfinedTestDispatcher()) {
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val tracker = LocationTracker(app, callbackExecutor = { it.run() })
        val job = launch { tracker.fixes().collect {} }
        runCurrent()
        assertThat(tracker.availability.value).isEqualTo(LocationAvailability.NoPermission)
        job.cancel(); runCurrent()
        assertThat(tracker.availability.value).isEqualTo(LocationAvailability.Idle)
    }

    @Test fun `location disabled is reported`() = runTest(UnconfinedTestDispatcher()) {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(lm).setLocationEnabled(false)
        val tracker = LocationTracker(app, callbackExecutor = { it.run() })
        val job = launch { tracker.fixes().collect {} }
        runCurrent()
        assertThat(tracker.availability.value).isEqualTo(LocationAvailability.LocationDisabled)
        job.cancel()
    }
}
