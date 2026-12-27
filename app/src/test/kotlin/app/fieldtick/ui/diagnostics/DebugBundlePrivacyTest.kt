package app.fieldtick.ui.diagnostics

import android.net.Uri
import app.fieldtick.engine.DeviceInfo
import app.fieldtick.engine.FindSummary
import app.fieldtick.engine.FindsInfo
import app.fieldtick.engine.GpsInfo
import app.fieldtick.engine.GpsStatus
import app.fieldtick.engine.LinkInfo
import app.fieldtick.engine.SurveyPhase
import app.fieldtick.engine.SurveyState
import app.fieldtick.engine.WatchInfo
import app.fieldtick.model.GeoFix
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.session.Target
import app.fieldtick.settings.CaptureFile
import app.fieldtick.ui.device.FakeMemory
import app.fieldtick.ui.device.FakeSurveyCommands
import app.fieldtick.ui.device.FakeText
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Before
import org.junit.Test

/** The debug bundle says "no personal data": prove it for every text entry. */
@OptIn(ExperimentalCoroutinesApi::class)
class DebugBundlePrivacyTest {
    private val main = UnconfinedTestDispatcher()
    @Before fun setUp() = Dispatchers.setMain(main)
    @After fun tearDown() = Dispatchers.resetMain()

    private val mac = "C4:4F:33:12:AB:9E"
    private val serial = "RC-110-000042"
    private val note = "under the old shaft by the birch"
    private val email = "alex.tester@example.com"
    private val phone = "+420 123 456 789"

    private val survey = SurveyState(
        phase = SurveyPhase.RUNNING,
        target = Target.Ble(mac, "RadiaCode-110#$serial"),
        link = LinkInfo(lastError = "GATT 133 on $mac"),
        device = DeviceInfo(serial, "RC-110", "4.15", "b1", 77.0),
        finds = FindsInfo(1, FindSummary(7, 1_000, 50.3729127, 12.9186403, 2.3, 180.0, 12.0, note)),
        gps = GpsInfo(GpsStatus.OK, 4f, 12, GeoFix(1, 2, 50.3729127, 12.9186403, 4f, altitudeM = 712.4)),
        watch = WatchInfo(nodes = listOf("a1b2c3d4")),
        log = listOf(
            "10:00:00 connecting to RadiaCode-110#$serial ($mac), attempt 1",
            "10:00:02 connected: $serial fw 4.15 (b1); layouts: device",
            "10:01:00 location lat=50.3729127 lon=12.9186403",
            "10:02:00 contact email=$email phone=$phone name=Alex",
            "10:03:00 {\"note\":\"$note\",\"email\":\"$email\",\"phone\":\"$phone\"}",
        ),
    )

    private val settingsSnapshot = """
        {"format":1,"entries":{
          "alarm.doseRateNotice":{"t":"d","v":"1.0"},
          "sharing.observerName":{"t":"s","v":"Alex Č."},
          "sharing.blurMeters":{"t":"i","v":500},
          "device.lastAddress":{"t":"s","v":"$mac"},
          "device.lastName":{"t":"s","v":"RadiaCode-110#$serial"},
          "device.bg.$serial":{"t":"s","v":"19.0;0.25"},
          "device.bg.RC-103-000111":{"t":"s","v":"8.0;0.2"},
          "map.lastCamera":{"t":"s","v":"50.3729,12.9186,15"}
        }}
    """.trimIndent()

    private inner class CapturingFiles(private val snapshot: String) : DiagnosticsFiles {
        var texts: Map<String, String> = emptyMap()
        var requestedCaptureCount: Int? = null
        override suspend fun listCaptures(): List<CaptureFile> = emptyList()
        override suspend fun delete(name: String) = false
        override suspend fun shareUri(name: String): Uri = throw UnsupportedOperationException()
        override suspend fun copyTo(name: String, target: Uri) = Unit
        override suspend fun settingsSnapshot(): String = snapshot
        override fun appInfo(): String = "app=app.fieldtick observer=Alex email=$email phone=$phone"
        override fun redactor(): DebugRedactor = DebugRedactor("per-install-salt")
        override suspend fun writeBundle(texts: Map<String, String>, captureCount: Int): Uri {
            this.texts = texts
            requestedCaptureCount = captureCount
            throw IllegalStateException("no Uri in JVM tests")
        }
    }

    private class Prefs : UiPrefsAccess {
        // groupDisplayName: a person's name in ui_prefs.txt (UiPrefs.toString()).
        val flow = MutableStateFlow(UiPrefs(ttsEngine = "com.github.olga_yakovleva.rhvoice.android", groupDisplayName = "Alex Tester"))
        override val prefs: Flow<UiPrefs> get() = flow
        override suspend fun update(transform: (UiPrefs) -> UiPrefs) = flow.update(transform)
    }

    private fun assertNoPersonalData(name: String, text: String) {
        for (secret in listOf(serial, "000042", mac, mac.lowercase(), "50.3729", "12.9186", "712.4", note, "birch", "Alex", "a1b2c3d4", email, phone)) {
            assertWithMessage("$name must not contain '$secret'").that(text).doesNotContain(secret)
        }
    }

    @Test fun `stored crash records are added to the bundle and redacted`() = runTest(main) {
        val files = CapturingFiles(settingsSnapshot)
        val crash = object : app.fieldtick.crash.CrashReportsAccess {
            override suspend fun prepare() = Unit
            override suspend fun list() = emptyList<app.fieldtick.model.crash.CrashRecord>()
            override suspend fun unseenCount() = 0
            override suspend fun markSeen() = Unit
            override suspend fun deleteAll() = Unit
            override suspend fun combinedText() = "java.lang.IllegalStateException at $serial device $mac $email"
            override var promptShown = false
        }
        val vm = DiagnosticsViewModel(
            MutableStateFlow(survey), FakeSurveyCommands(), Prefs(), files, FakeMemory(), clearSessionLog = {}, text = FakeText,
            elapsedMs = { 0 }, wallMs = { 0 }, tickMs = 1_000, crash = crash,
        )
        vm.exportBundle()
        runCurrent()
        val text = files.texts.getValue("crashes.txt")
        assertThat(text).contains("IllegalStateException")
        assertNoPersonalData("crashes.txt", text)
    }

    private fun crashAccess(watch: suspend () -> app.fieldtick.crash.WatchCrashFetch) = object : app.fieldtick.crash.CrashReportsAccess {
        override suspend fun prepare() = Unit
        override suspend fun list() = emptyList<app.fieldtick.model.crash.CrashRecord>()
        override suspend fun unseenCount() = 0
        override suspend fun markSeen() = Unit
        override suspend fun deleteAll() = Unit
        override suspend fun combinedText() = ""
        override var promptShown = false
        override suspend fun watchCrashes() = watch()
    }

    private fun TestScope.exportWith(crash: app.fieldtick.crash.CrashReportsAccess): CapturingFiles {
        val files = CapturingFiles(settingsSnapshot)
        val vm = DiagnosticsViewModel(
            MutableStateFlow(survey), FakeSurveyCommands(), Prefs(), files, FakeMemory(), clearSessionLog = {}, text = FakeText,
            elapsedMs = { 0 }, wallMs = { 0 }, tickMs = 1_000, crash = crash,
        )
        vm.exportBundle()
        runCurrent()
        return files
    }

    @Test fun `watch crash records are added as watch-crashes txt, scrubbed again and redacted`() = runTest(main) {
        val report = app.fieldtick.wearbridge.WatchCrashReport(
            1, "1.0 (1)", "Wear OS 5", "Test Watch",
            listOf(
                app.fieldtick.wearbridge.WatchCrashEntry(
                    "crash-1700000000000-CRASH.txt", 1_700_000_000_000L, app.fieldtick.model.crash.CrashKind.CRASH,
                    "summary=boom\njava.lang.IllegalStateException at $serial device $mac $email lat=50.3729127",
                ),
            ),
        )
        val files = exportWith(crashAccess { app.fieldtick.crash.WatchCrashFetch.Reply(report) })
        val text = files.texts.getValue("watch-crashes.txt")
        assertThat(text).contains("IllegalStateException")
        assertThat(text).contains("app=1.0 (1)")
        assertNoPersonalData("watch-crashes.txt", text)
        assertThat(text).doesNotContain("50.3729127")
        assertThat(files.texts.getValue("README.txt")).contains("watch: 1 crash record(s)")
    }

    @Test fun `no watch reply still builds the bundle and says the watch was not reachable`() = runTest(main) {
        val files = exportWith(crashAccess { app.fieldtick.crash.WatchCrashFetch.Unreachable })
        assertThat(files.texts).doesNotContainKey("watch-crashes.txt")
        assertThat(files.texts.getValue("README.txt")).contains("watch: not reachable")
        assertThat(files.texts.keys).containsAtLeast("README.txt", "log.txt", "state.txt")
    }

    @Test fun `a failing watch lookup never breaks the bug report`() = runTest(main) {
        val files = exportWith(crashAccess { error("data layer exploded") })
        assertThat(files.texts.getValue("README.txt")).contains("watch: not reachable")
    }

    @Test fun `every bundle entry is free of locations, notes, names and raw identifiers`() = runTest(main) {
        val files = CapturingFiles(settingsSnapshot)
        val vm = DiagnosticsViewModel(
            MutableStateFlow(survey), FakeSurveyCommands(), Prefs(), files, FakeMemory(), clearSessionLog = {}, text = FakeText,
            elapsedMs = { 0 }, wallMs = { 0 }, tickMs = 1_000,
        )
        vm.exportBundle()
        runCurrent()
        assertThat(files.texts.keys).containsAtLeast("README.txt", "log.txt", "state.txt", "device.txt", "settings.json", "ui_prefs.txt")
        assertThat(files.requestedCaptureCount).isEqualTo(0)
        files.texts.forEach { (name, text) -> assertNoPersonalData(name, text) }

        // Still useful for debugging: model, firmware, stable hashes, counts and non-personal settings.
        val r = DebugRedactor("per-install-salt")
        val device = files.texts.getValue("device.txt")
        assertThat(device).contains("model=RC-110")
        assertThat(device).contains("serial=RC-110-" + r.hash(serial))
        assertThat(device).contains("MAC" + r.hash(mac))
        val state = files.texts.getValue("state.txt")
        assertThat(state).contains("hasFix=true")
        assertThat(state).contains("noteChars=${note.length}")
        assertThat(state).contains("hasLocation=true")
        assertThat(files.texts.getValue("log.txt")).contains("RC-110-" + r.hash(serial))
        assertThat(files.texts.getValue("README.txt")).contains("FieldTick bug report")
        assertThat(files.texts.getValue("README.txt")).contains("no locations")

        val settings = Json.parseToJsonElement(files.texts.getValue("settings.json")).jsonObject
        val entries = settings.getValue("entries").jsonObject
        assertThat(entries.keys).containsExactly("alarm.doseRateNotice", "sharing.blurMeters")
        assertThat(settings.getValue("deviceBackgrounds").toString()).isEqualTo("2")
        assertThat(settings.getValue("omittedKeys").toString()).contains("map.lastCamera")
    }

    @Test fun `hashes are stable per install but differ between installs`() {
        val a = DebugRedactor("install-a")
        assertThat(a.hash(serial)).isEqualTo(a.hash(serial.lowercase()))
        assertThat(a.hash(serial)).isNotEqualTo(DebugRedactor("install-b").hash(serial))
        assertThat(a.hash(serial)).matches("#[0-9a-f]{8}")
        assertThat(a.text("addr C4-4F-33-12-AB-9E")).isEqualTo("addr MAC" + a.hash(mac))
        assertThat(a.text("config-$serial-4.15.txt")).isEqualTo("config-RC-110-${a.hash(serial)}-4.15.txt")
        assertThat(a.text("at 50.372912, 12.918640 now")).isEqualTo("at <coordinates> now")
        assertThat(a.hash("")).isEmpty()
    }

    @Test fun nonRadiaCodeIdentifiersAreRedacted() {
        val r = DebugRedactor("per-install-salt")
        val redacted = r.text("serial=SC-1 host=192.168.1.20 watchId=a1b2c3d4 {\"deviceSerial\":\"BG-1234\"}")
        for (secret in listOf("SC-1", "192.168.1.20", "a1b2c3d4", "BG-1234")) {
            assertThat(redacted).doesNotContain(secret)
        }
        assertThat(redacted).contains(r.hash("SC-1"))
        assertThat(redacted).contains(r.hash("192.168.1.20"))
        assertThat(redacted).contains(r.hash("a1b2c3d4"))
        assertThat(redacted).contains(r.hash("BG-1234"))
    }

    @Test fun contactFieldsJsonTextAndDeviceNamesAreRedacted() {
        val r = DebugRedactor("per-install-salt")
        val redacted = r.text("email=$email phone=$phone {\"name\":\"Alex\",\"note\":\"$note\"}")
        for (secret in listOf(email, phone, "Alex", note)) {
            assertThat(redacted).doesNotContain(secret)
        }
        val target = DiagnosticsLogic.target(Target.Ble(mac, "Alex's detector"), r)
        assertThat(target).doesNotContain("Alex")
        assertThat(target).contains(r.hash("Alex's detector"))

        val nonPersonal = r.text("error=null, outputRoute=NONE, name=Alex")
        assertThat(nonPersonal).contains("error=null")
        assertThat(nonPersonal).contains("outputRoute=NONE")
        assertThat(nonPersonal).doesNotContain("Alex")
    }

    @Test fun `international phone numbers and escaped JSON are redacted`() {
        val r = DebugRedactor("per-install-salt")
        assertThat(r.text("phone: $phone")).doesNotContain(phone)
        assertThat(r.text("called $phone about the detector")).doesNotContain(phone)

        val escapedNote = "he said \\\"the birch shaft\\\" ok"
        assertThat(r.text("{\"note\":\"$escapedNote\"}")).isEqualTo("{\"note\":\"<redacted>\"}")
        val escapedId = r.text("{\"watchId\":\"abc\\\"def\"}")
        assertThat(escapedId).doesNotContain("abc")
        assertThat(escapedId).doesNotContain("def")
    }

    @Test fun `redaction is idempotent and preserves hashes`() {
        val r = DebugRedactor("per-install-salt")
        val routeHash = r.hash("Alex's earbuds")
        val once = r.text("outputRoute=$routeHash, serial=$serial, email=$email")
        assertThat(once).contains(routeHash)
        assertThat(r.text(once)).isEqualTo(once)

        val json = r.text("{\"error\":\"settings unavailable\"}")
        assertThat(r.text(json)).isEqualTo(json)
    }
}
