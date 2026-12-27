package app.fieldtick.demo

import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import org.junit.Test
import org.junit.runner.RunWith

/**
 * FGS type location: the survey service records the GPS track of a user-started survey while the phone is in a
 * pocket. A mock GPS provider walks a short route (the emulator has no real fix).
 *
 * Needs (record.sh does it): location permission granted before the run and the app allowed as mock-location app.
 */
@DemoVideo
@RunWith(AndroidJUnit4::class)
class LocationDemo {
    private val d = Demo()

    @Test
    fun locationDemo() {
        d.shell("appops set ${d.ctx.packageName} android:mock_location allow")
        val lm = d.ctx.getSystemService(LocationManager::class.java)
        val provider = LocationManager.GPS_PROVIDER
        runCatching { lm.removeTestProvider(provider) }
        lm.addTestProvider(provider, false, false, false, false, true, true, true, Criteria.POWER_LOW, Criteria.ACCURACY_FINE)
        lm.setTestProviderEnabled(provider, true)
        // Jachymov area, walking north at ~1.4 m/s.
        var lat = 50.3700
        val lon = 12.8500
        fun fix() {
            val l = Location(provider).apply {
                latitude = lat
                longitude = lon
                accuracy = 4f
                altitude = 640.0
                speed = 1.4f
                time = System.currentTimeMillis()
                elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            }
            lm.setTestProviderLocation(provider, l)
        }
        fix()

        try {
            d.launchApp()
            d.caption("FieldTick records the survey track with GPS while the survey runs", 3_000)
            d.passOnboardingTo(d.str("ft_setup_ready_simulator"))
            d.tapRequired(d.text(d.str("ft_setup_ready_simulator")), "Try with simulator")
            d.allowPermissionDialogs()
            d.pause(2_500)
            d.caption("Survey started by the user (simulated detector, location permission granted)", 3_500)

            // Walk: ~1 fix per second.
            val feeder = Thread {
                repeat(75) {
                    runCatching { fix() }
                    lat += 0.0000126 // ~1.4 m
                    SystemClock.sleep(1_000)
                }
            }.also { it.start() }

            d.caption("Open the Map: the GPS track grows as the user walks", 2_500)
            d.tap(d.text(d.str("ft_tab_map")))
            d.pause(10_000)
            d.caption("Track and current position", 8_000)

            d.caption("Back on Live: GPS accuracy in the status row", 2_500)
            d.tap(d.text(d.str("ft_tab_live")))
            d.pause(5_000)

            d.caption("With the screen off or another app on top, the service keeps recording", 2_500)
            d.device.pressHome()
            d.pause(8_000)
            d.openShade(4_000)
            d.caption("The notification shows the survey is running; the location indicator is on", 3_000)
            d.tap(d.anyOf(d.str("ft_notif_stop")), 5_000)
            d.pause(2_000)
            d.closeShade()
            d.caption("User ends the survey: GPS recording stops", 3_500)
            feeder.interrupt()
        } finally {
            runCatching { lm.removeTestProvider(provider) }
        }
    }
}
