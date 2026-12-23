package app.fieldtick.data.settings

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import app.fieldtick.model.AppSettings
import app.fieldtick.model.SoundMode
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
class SettingsRepositoryTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val scopes = mutableListOf<CoroutineScope>()

    private fun repo(name: String, pending: File? = null): SettingsRepository {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val ds = PreferenceDataStoreFactory.create(scope = scope) { File(ctx.filesDir, "$name.preferences_pb") }
        return SettingsRepository(ds, pending)
    }

    @After fun tearDown() = scopes.forEach { it.cancel() }

    @Test fun defaultsThenUpdatesAreObserved() = runBlocking<Unit> {
        val r = repo("a")
        r.settings.test {
            assertThat(awaitItem()).isEqualTo(AppSettings())
            r.update { it.copy(audio = it.audio.copy(soundMode = SoundMode.GEIGER)) }
            assertThat(awaitItem().audio.soundMode).isEqualTo(SoundMode.GEIGER)
            // a device-memory change does not re-emit settings
            r.rememberDevice("AA:BB", "RC-110")
            r.update { it.copy(display = it.display.copy(gloveMode = true)) }
            assertThat(awaitItem().display.gloveMode).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(r.currentDevice().lastDeviceAddress).isEqualTo("AA:BB")
    }

    @Test fun rememberDeviceDriverId() = runBlocking<Unit> {
        val r = repo("driver")
        r.rememberDevice("AA:BB", "RC-110")
        assertThat(r.currentDevice().lastDeviceDriverId).isNull()
        assertThat(r.currentDevice().lastDeviceDriverIdOrDefault).isEqualTo("radiacode")
        r.rememberDevice("CC:DD", "SC-1", driverId = "scinticore")
        assertThat(r.currentDevice().lastDeviceDriverId).isEqualTo("scinticore")
        // Same address, driver not given: kept.
        r.rememberDevice("CC:DD", null)
        assertThat(r.currentDevice().lastDeviceDriverId).isEqualTo("scinticore")
        assertThat(r.currentDevice().lastDeviceName).isEqualTo("SC-1")
        // Another address without a driver: never inherits the previous device's driver.
        r.rememberDevice("EE:FF", "RC-103")
        assertThat(r.currentDevice().lastDeviceDriverId).isNull()
        r.rememberDevice("CC:DD", "SC-1", driverId = "scinticore")
        r.forgetDevice()
        with(r.currentDevice()) {
            assertThat(lastDeviceAddress).isNull()
            assertThat(lastDeviceName).isNull()
            assertThat(lastDeviceDriverId).isNull()
        }
        // The app's own "forget" (address/name nulled through updateDevice) clears the driver as well.
        r.rememberDevice("CC:DD", "SC-1", driverId = "scinticore")
        r.updateDevice { it.copy(lastDeviceAddress = null, lastDeviceName = null) }
        assertThat(r.currentDevice().lastDeviceDriverId).isNull()
    }

    @Test fun backgroundsPerDevice() = runBlocking<Unit> {
        val r = repo("b")
        r.saveBackground("RC-110-1", DeviceBackground(20.0, 0.26, 1))
        r.saveBackground("RC-103-2", DeviceBackground(8.0, 0.25, 2))
        r.clearBackground("RC-103-2")
        r.setAutoResume(false)
        val d = r.currentDevice()
        assertThat(d.backgrounds).containsExactly("RC-110-1", DeviceBackground(20.0, 0.26, 1))
        assertThat(d.autoResume).isFalse()
    }

    @Test fun snapshotExportImportRoundTrip() = runBlocking<Unit> {
        val a = repo("c")
        val s = a.update { it.copy(audio = it.audio.copy(volume = 0.123f, ttsLanguageTag = "sk-SK"), alarm = it.alarm.copy(hotspotSigma = 3.3)) }
        a.saveBackground("RC-110-1", DeviceBackground(20.5, 0.26, 99))
        val json = a.exportSnapshot()

        val b = repo("d")
        b.importSnapshot(json)
        assertThat(b.current()).isEqualTo(s)
        assertThat(b.currentDevice().backgrounds["RC-110-1"]).isEqualTo(DeviceBackground(20.5, 0.26, 99))
    }

    @Test fun pendingImportAppliedBeforeFirstRead() = runBlocking<Unit> {
        val a = repo("e")
        a.update { it.copy(map = it.map.copy(heatCellMeters = 9)) }
        val pending = File(ctx.filesDir, "pending.json").apply { writeText(a.exportSnapshot()) }
        val b = repo("f", pending)
        assertThat(b.current().map.heatCellMeters).isEqualTo(9)
        assertThat(pending.exists()).isFalse()
    }

    @Test fun corruptPendingImportIsDiscarded() = runBlocking<Unit> {
        val pending = File(ctx.filesDir, "bad.json").apply { writeText("{not json") }
        val b = repo("g", pending)
        assertThat(b.current()).isEqualTo(AppSettings())
        assertThat(pending.exists()).isFalse()
    }

    @Test fun corruptFileResetsToDefaults() = runBlocking<Unit> {
        val f = File(ctx.filesDir, "datastore/corrupt.preferences_pb").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(-1, -2, -3, 7, 7, 7)) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        assertThat(f.exists()).isTrue()
        val r = SettingsRepository(SettingsRepository.createDataStore(ctx, scope, "corrupt"))
        assertThat(r.current()).isEqualTo(AppSettings())
        r.update { it.copy(watch = it.watch.copy(relayHz = 3)) }
        assertThat(r.current().watch.relayHz).isEqualTo(3)
    }
}
