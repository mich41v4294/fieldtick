package app.fieldtick.integrations

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.integration.schema.AlarmEvent
import app.fieldtick.integration.schema.AlarmEventKind
import app.fieldtick.integration.schema.DetectorPayload
import app.fieldtick.integration.schema.FindEvent
import app.fieldtick.integration.schema.LocationPayload
import app.fieldtick.integration.schema.PrivacyOptions
import app.fieldtick.integration.schema.ReadingEvent
import app.fieldtick.integration.schema.SensorKind
import app.fieldtick.integration.schema.SessionEvent
import app.fieldtick.integration.schema.SessionEventKind
import app.fieldtick.integration.schema.WireAlarmLevel
import app.fieldtick.integration.schema.WireLinkState
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LocalBroadcastSenderTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    private val detector = DetectorPayload(
        driver = "radiacode",
        vendor = "RadiaCode",
        model = "RC-110",
        sensorKind = SensorKind.SCINTILLATOR,
        firmware = "4.15",
        serial = "RC-110-SECRET42",
        simulated = false,
    )

    private val location = LocationPayload(
        lat = 50.087451,
        lon = 14.420671,
        accuracy_m = 4.0,
        alt_m = 235.0,
    )

    private fun sampleReading(ts: Long = 1_798_029_296_000L) = ReadingEvent(
        timestampMs = ts,
        doseRate_uSvh = 0.245,
        countRate_cps = 18.75,
        dose_uSv = 0.012,
        ratio_bg = 1.4,
        sigma = 2.0,
        alarmLevel = WireAlarmLevel.NONE,
        link = WireLinkState.CONNECTED,
        detector = detector,
        location = location,
        sessionId = 9L,
    )

    @Test
    fun allowListSendsExplicitPackageIntentAndRespectsPrivacy() {
        val sender = LocalBroadcastSender(app, clockMs = { 1000L }, monotonicMs = { 10_000L })
        sender.configure(
            BroadcastConfig(
                enabled = true,
                deliveryMode = BroadcastDeliveryMode.ALLOW_LIST,
                allowedPackages = setOf("net.dinglisch.android.taskerm", "com.arlosoft.macrodroid"),
                privacy = PrivacyOptions.STRICT,
            ),
        )
        val count = sender.emit(sampleReading())
        assertThat(count).isEqualTo(2)

        val broadcasts = shadowOf(app).broadcastIntents
        assertThat(broadcasts).hasSize(2)
        assertThat(broadcasts.map { it.`package` }).containsExactly("net.dinglisch.android.taskerm", "com.arlosoft.macrodroid")
        for (i in broadcasts) {
            assertThat(i.action).isEqualTo(LocalBroadcastSender.ACTION_READING)
            assertThat(i.getIntExtra(LocalBroadcastSender.EXTRA_VERSION, -1)).isEqualTo(1)
            assertThat(i.getLongExtra(LocalBroadcastSender.EXTRA_TIMESTAMP, -1L)).isEqualTo(1_798_029_296_000L)
            assertThat(i.getDoubleExtra(LocalBroadcastSender.EXTRA_DOSE_RATE, -1.0)).isWithin(1e-6).of(0.245)
            assertThat(i.getDoubleExtra(LocalBroadcastSender.EXTRA_COUNT_RATE, -1.0)).isWithin(1e-6).of(18.75)
            assertThat(i.getStringExtra(LocalBroadcastSender.EXTRA_ALARM_LEVEL)).isEqualTo("none")
            val json = i.getStringExtra(LocalBroadcastSender.EXTRA_JSON)!!
            assertThat(json).doesNotContain("SECRET42")
            assertThat(json).doesNotContain("\"serial\"")
            assertThat(json).doesNotContain("\"location\"")
            assertThat(json).doesNotContain("50.087451")
        }
    }

    @Test
    fun openBroadcastSetsIncludeStoppedPackagesFlag() {
        val sender = LocalBroadcastSender(app, monotonicMs = { 10_000L })
        sender.configure(BroadcastConfig(enabled = true, deliveryMode = BroadcastDeliveryMode.OPEN))
        assertThat(sender.emit(sampleReading())).isEqualTo(1)
        val i = shadowOf(app).broadcastIntents.single()
        assertThat(i.`package`).isNull()
        assertThat(i.flags and Intent.FLAG_INCLUDE_STOPPED_PACKAGES).isNotEqualTo(0)
    }

    @Test
    fun permissionModeBroadcastsWithCustomPermission() {
        val sender = LocalBroadcastSender(app, monotonicMs = { 10_000L })
        sender.configure(BroadcastConfig(enabled = true, deliveryMode = BroadcastDeliveryMode.PERMISSION))
        assertThat(sender.emit(sampleReading())).isEqualTo(1)
        val sent = shadowOf(app).broadcastIntents.single()
        assertThat(sent.action).isEqualTo(LocalBroadcastSender.ACTION_READING)
        // Robolectric records broadcastIntents; verify test broadcast reports permission mode clearly.
        val res = sender.sendTestBroadcast()
        assertThat(res.ok).isTrue()
        assertThat(res.mode).isEqualTo(BroadcastDeliveryMode.PERMISSION)
        assertThat(res.detail).contains(LocalBroadcastSender.PERMISSION_RECEIVE_DATA)
    }

    @Test
    fun rateLimitsReadingsWhileAlarmsAndSessionsSendImmediatelyAndFindsDefaultOff() {
        var now = 10_000L
        val sender = LocalBroadcastSender(app, monotonicMs = { now })
        sender.configure(
            BroadcastConfig(
                enabled = true,
                deliveryMode = BroadcastDeliveryMode.OPEN,
                minIntervalMs = 1_000L,
            ),
        )
        assertThat(sender.emit(sampleReading(1_000L))).isEqualTo(1)
        now += 200L
        assertThat(sender.emit(sampleReading(1_200L))).isEqualTo(0) // throttled
        assertThat(sender.status.value.rateLimitedCount).isEqualTo(1L)

        // Alarm bypasses rate limiting immediately!
        assertThat(
            sender.emit(
                AlarmEvent(
                    timestampMs = 1_250L,
                    event = AlarmEventKind.RAISED,
                    alarmLevel = WireAlarmLevel.DANGER,
                    kind = "dose_rate",
                    active = true,
                    message = "Danger",
                    doseRate_uSvh = 120.0,
                    detector = detector,
                ),
            ),
        ).isEqualTo(1)

        // Session event also emits immediately.
        assertThat(
            sender.emit(
                SessionEvent(
                    timestampMs = 1_300L,
                    event = SessionEventKind.STARTED,
                    sessionId = 1L,
                    detector = detector,
                ),
            ),
        ).isEqualTo(1)

        // Find is OFF by default.
        assertThat(sender.emit(FindEvent(1_400L, 1L, 5.0, 400.0, detector = detector))).isEqualTo(0)

        // Opting in to finds enables it.
        sender.configure(BroadcastConfig(enabled = true, deliveryMode = BroadcastDeliveryMode.OPEN, emitFinds = true))
        assertThat(sender.emit(FindEvent(1_500L, 2L, 5.0, 400.0, detector = detector))).isEqualTo(1)
    }

    @Test
    fun testBroadcastReportsFailureWhenAllowListEmpty() {
        val sender = LocalBroadcastSender(app)
        sender.configure(BroadcastConfig(enabled = true, deliveryMode = BroadcastDeliveryMode.ALLOW_LIST, allowedPackages = emptySet()))
        val res = sender.sendTestBroadcast()
        assertThat(res.ok).isFalse()
        assertThat(res.deliveredTargets).isEqualTo(0)
    }
}
