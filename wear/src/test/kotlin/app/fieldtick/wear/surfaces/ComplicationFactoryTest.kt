package app.fieldtick.wear.surfaces

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationText
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.GoalProgressComplicationData
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.MonochromaticImageComplicationData
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.wear.WatchPrefs
import app.fieldtick.wear.logic.FrameSnapshot
import app.fieldtick.wear.logic.FreshnessRules
import app.fieldtick.wear.logic.SurfaceModel
import app.fieldtick.wear.logic.SurfaceRules
import app.fieldtick.wear.logic.SurfaceStatus
import app.fieldtick.wearbridge.LiveFrame
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ComplicationFactoryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val factory = ComplicationFactory(context, tapAction = null, locale = Locale.US)
    private val types = listOf(
        ComplicationType.SHORT_TEXT, ComplicationType.LONG_TEXT, ComplicationType.RANGED_VALUE,
        ComplicationType.MONOCHROMATIC_IMAGE, ComplicationType.SMALL_IMAGE, ComplicationType.GOAL_PROGRESS,
    )

    private val wall0 = 1_766_000_000_000L
    private val el0 = 50_000_000L
    private val frame = LiveFrame(
        timestampMs = wall0, doseRateMicroSvH = 0.124f, cps = 21.3f, cpsErrPct = 8f, backgroundRatio = 1.4f,
        link = LinkState.CONNECTED, alarm = AlarmLevel.NONE, deviceBatteryPct = 80, muted = false,
        sessionDoseMicroSv = 0.42f, deviceDoseMicroSv = 118f, sessionDoseAlarmMicroSv = 10f,
    )

    private fun model(f: LiveFrame? = frame, ageMs: Long = 0, heroCps: Boolean = false): SurfaceModel =
        SurfaceRules.model(f?.let { FrameSnapshot(it, wall0, el0) }, wall0 + ageMs, el0 + ageMs, heroCps)

    private val states: Map<String, SurfaceModel> by lazy {
        mapOf(
            "no data" to model(f = null),
            "live" to model(),
            "live cps" to model(heroCps = true),
            "live danger" to model(frame.copy(doseRateMicroSvH = 250f, cps = 40_000f, alarm = AlarmLevel.DANGER)),
            "lagging" to model(ageMs = 8_000),
            "offline" to model(frame.copy(link = LinkState.RECONNECTING)),
            "stale" to model(ageMs = 120_000),
            "ended" to model(frame.copy(link = LinkState.DISCONNECTED)),
            "no doses" to model(frame.copy(sessionDoseMicroSv = Float.NaN, deviceDoseMicroSv = Float.NaN, sessionDoseAlarmMicroSv = Float.NaN)),
            "huge dose no alarm" to model(frame.copy(sessionDoseMicroSv = 4_321f, sessionDoseAlarmMicroSv = Float.NaN)),
        )
    }

    @Before fun reset() = Surfaces.resetForTest()

    @After fun cleanUp() = Surfaces.resetForTest()

    @Suppress("RestrictedApi")
    private fun ComplicationData.check(): ComplicationData = apply { validate(); asWireComplicationData() }

    private fun ComplicationText?.at(ms: Long): String = this!!.getTextAt(context.resources, Instant.ofEpochMilli(ms)).toString()

    @Test fun everyKindTypeAndStateProducesValidData() {
        for (kind in ComplicationKind.entries) for (type in types.filter { factory.supports(kind, it) }) for ((name, m) in states) {
            val t = factory.timeline(kind, type, m, graceMs = 10_000)
            assertWithMessage("$kind $type $name").that(t).isNotNull()
            assertThat(t!!.defaultComplicationData.type).isEqualTo(type)
            t.defaultComplicationData.check()
            t.timelineEntries.forEach { assertThat(it.complicationData.type).isEqualTo(type); it.complicationData.check() }
        }
    }

    @Test fun unsupportedTypesReturnNull() {
        assertThat(factory.data(ComplicationKind.DOSE_RATE, ComplicationType.PHOTO_IMAGE, model())).isNull()
        assertThat(factory.supports(ComplicationKind.DOSE_RATE, ComplicationType.GOAL_PROGRESS)).isFalse()
        assertThat(factory.supports(ComplicationKind.DOSE_RATE, ComplicationType.PHOTO_IMAGE)).isFalse()
        assertThat(factory.supports(ComplicationKind.STATUS, ComplicationType.GOAL_PROGRESS)).isFalse()
        assertThat(factory.data(ComplicationKind.STATUS, ComplicationType.GOAL_PROGRESS, model())).isNull()
    }

    /** The Watch Face Format faces read the alarm level from the status gauge value (0..5). */
    @Test fun statusGaugeCarriesTheAlarmLevelCode() {
        fun code(m: SurfaceModel) = (factory.data(ComplicationKind.STATUS, ComplicationType.RANGED_VALUE, m) as RangedValueComplicationData).value
        assertThat(factory.supports(ComplicationKind.STATUS, ComplicationType.RANGED_VALUE)).isTrue()
        assertThat(code(model())).isEqualTo(0f)
        assertThat(code(model(frame.copy(alarm = AlarmLevel.NOTICE)))).isEqualTo(1f)
        assertThat(code(model(frame.copy(alarm = AlarmLevel.WARNING)))).isEqualTo(2f)
        assertThat(code(model(frame.copy(alarm = AlarmLevel.DANGER)))).isEqualTo(3f)
        assertThat(code(model(frame.copy(alarm = AlarmLevel.CONNECTION_LOST)))).isEqualTo(4f)
        // A silent phone raises the connection-lost level itself.
        assertThat(code(model(ageMs = 120_000))).isEqualTo(4f)
        assertThat(code(model(f = null))).isEqualTo(5f)
    }

    @Test fun statusPrefersTheAlarmLevel() {
        for ((level, name) in listOf(
            AlarmLevel.NOTICE to "Notice",
            AlarmLevel.WARNING to "Warning",
            AlarmLevel.DANGER to "ALARM",
            AlarmLevel.CONNECTION_LOST to "Connection lost",
        )) {
            val d = factory.data(ComplicationKind.STATUS, ComplicationType.SHORT_TEXT, model(frame.copy(alarm = level))) as ShortTextComplicationData
            // SHORT_TEXT stays within Samsung's ~7 characters: "Connection lost" becomes "offline".
            assertWithMessage(level.name).that(d.text.at(wall0)).isEqualTo(if (level == AlarmLevel.CONNECTION_LOST) "offline" else name)
            // With an alarm the level *is* the title; no extra label.
            assertThat(d.title).isNull()
            val l = factory.data(ComplicationKind.STATUS, ComplicationType.LONG_TEXT, model(frame.copy(alarm = level))) as LongTextComplicationData
            assertWithMessage(level.name).that(l.title.at(wall0)).isEqualTo(name)
        }
    }

    @Test fun statusLiveShowsTheProspectingDetails() {
        val rec = model(frame.copy(recording = true))
        val s = factory.data(ComplicationKind.STATUS, ComplicationType.SHORT_TEXT, rec) as ShortTextComplicationData
        // Recording wins over the battery in the short form.
        assertThat(s.text.at(wall0)).isEqualTo("REC")
        assertThat(s.title.at(wall0)).isEqualTo("Status")
        val noRec = factory.data(ComplicationKind.STATUS, ComplicationType.SHORT_TEXT, model()) as ShortTextComplicationData
        assertThat(noRec.text.at(wall0)).isEqualTo("80%")
        val l = factory.data(ComplicationKind.STATUS, ComplicationType.LONG_TEXT, rec) as LongTextComplicationData
        assertThat(l.title.at(wall0)).isEqualTo("Status")
        assertThat(l.text.at(wall0)).isEqualTo("×1.4 background · Battery 80% · REC")
        val broken = SurfaceRules.model(
            FrameSnapshot(frame.copy(muted = true, recording = true), wall0, el0), wall0, el0, false, phoneReachable = false,
        )
        val bl = factory.data(ComplicationKind.STATUS, ComplicationType.LONG_TEXT, broken) as LongTextComplicationData
        assertThat(bl.text.at(wall0)).isEqualTo("×1.4 background · Battery 80% · REC · Muted · Not reachable")
    }

    @Test fun statusSaysOfflineAndAges() {
        val o = factory.data(ComplicationKind.STATUS, ComplicationType.SHORT_TEXT, model(frame.copy(link = LinkState.RECONNECTING))) as ShortTextComplicationData
        assertThat(o.text.at(wall0)).isEqualTo("offline")
        // Stale data carries the CONNECTION_LOST level, which the status slot shows as the alarm.
        val stale = factory.data(ComplicationKind.STATUS, ComplicationType.SHORT_TEXT, model(ageMs = 120_000)) as ShortTextComplicationData
        assertThat(stale.text.at(wall0 + 120_000)).isEqualTo("offline")
        assertThat(stale.title).isNull()
        val ended = factory.data(ComplicationKind.STATUS, ComplicationType.LONG_TEXT, model(frame.copy(link = LinkState.DISCONNECTED))) as LongTextComplicationData
        assertThat(ended.text.at(wall0)).isEqualTo("Session ended")
        val none = factory.data(ComplicationKind.STATUS, ComplicationType.LONG_TEXT, model(f = null)) as LongTextComplicationData
        assertThat(none.text.at(wall0)).isEqualTo("No session")
    }

    @Test fun liveDoseRateShortText() {
        val d = factory.data(ComplicationKind.DOSE_RATE, ComplicationType.SHORT_TEXT, model()) as ShortTextComplicationData
        assertThat(d.text.at(wall0)).isEqualTo("0.124")
        assertThat(d.title.at(wall0)).isEqualTo("μSv/h")
        assertThat(d.monochromaticImage).isNotNull()
        val c = factory.data(ComplicationKind.DOSE_RATE, ComplicationType.SHORT_TEXT, model(heroCps = true)) as ShortTextComplicationData
        assertThat(c.text.at(wall0)).isEqualTo("21.3")
        assertThat(c.title.at(wall0)).isEqualTo("cps")
    }

    @Test fun liveDoseRateLongTextAndGauge() {
        val l = factory.data(ComplicationKind.DOSE_RATE, ComplicationType.LONG_TEXT, model()) as LongTextComplicationData
        assertThat(l.text.at(wall0)).isEqualTo("0.124 μSv/h · Normal")
        assertThat(l.title.at(wall0)).isEqualTo("×1.4 background")
        val w = factory.data(ComplicationKind.DOSE_RATE, ComplicationType.LONG_TEXT, model(frame.copy(alarm = AlarmLevel.WARNING))) as LongTextComplicationData
        assertThat(w.title.at(wall0)).isEqualTo("Warning")
        val r = factory.data(ComplicationKind.DOSE_RATE, ComplicationType.RANGED_VALUE, model()) as RangedValueComplicationData
        assertThat(r.min).isEqualTo(0f)
        assertThat(r.max).isEqualTo(1f)
        assertThat(r.value).isWithin(1e-6f).of(SurfaceRules.gaugeFraction(0.124f))
        assertThat(r.colorRamp).isNotNull()
        assertThat(r.title.at(wall0)).isEqualTo("μSv/h")
    }

    /** The two dose complications must never be confusable: name, unit and accessibility text differ. */
    @Test fun rateAndDoseAreLabelledDistinctly() {
        val rate = factory.data(ComplicationKind.DOSE_RATE, ComplicationType.SHORT_TEXT, model()) as ShortTextComplicationData
        val dose = factory.data(ComplicationKind.CUMULATIVE_DOSE, ComplicationType.SHORT_TEXT, model()) as ShortTextComplicationData
        assertThat(rate.title!!.at(wall0)).isEqualTo("μSv/h")
        assertThat(dose.title!!.at(wall0)).isEqualTo("μSv")
        // TalkBack hears which quantity is which, with its unit.
        assertThat(rate.contentDescription!!.at(wall0)).isEqualTo("Current dose rate 0.124 μSv/h")
        assertThat(dose.contentDescription!!.at(wall0)).isEqualTo("Accumulated dose 0.420 μSv")
        // The gauge forms carry the same short unit titles; the two stay apart by icon, ramp and TalkBack text.
        val rateGauge = factory.data(ComplicationKind.DOSE_RATE, ComplicationType.RANGED_VALUE, model()) as RangedValueComplicationData
        val doseGauge = factory.data(ComplicationKind.CUMULATIVE_DOSE, ComplicationType.RANGED_VALUE, model()) as RangedValueComplicationData
        assertThat(rateGauge.title!!.at(wall0)).isEqualTo("μSv/h")
        assertThat(doseGauge.title!!.at(wall0)).isEqualTo("μSv")
    }

    @Test fun staleNeverShowsTheOldRate() {
        val m = model(ageMs = 120_000)
        val s = factory.data(ComplicationKind.DOSE_RATE, ComplicationType.SHORT_TEXT, m) as ShortTextComplicationData
        assertThat(s.text.at(wall0 + 120_000)).isEqualTo("–")
        // Title is the age, kept current by the watch face.
        assertThat(s.title.at(wall0 + 120_000)).contains("2")
        assertThat(s.title.at(wall0 + 600_000)).contains("10")
        val l = factory.data(ComplicationKind.DOSE_RATE, ComplicationType.LONG_TEXT, m) as LongTextComplicationData
        assertThat(l.text.at(wall0 + 120_000)).startsWith("No data · ")
        assertThat(l.text.at(wall0 + 120_000)).doesNotContain("0.124")
        val r = factory.data(ComplicationKind.DOSE_RATE, ComplicationType.RANGED_VALUE, m) as RangedValueComplicationData
        assertThat(r.value).isEqualTo(0f)
        assertThat(r.text.at(wall0)).isEqualTo("–")
    }

    @Test fun offlineAndNoDataSaySo() {
        val o = factory.data(ComplicationKind.DOSE_RATE, ComplicationType.LONG_TEXT, model(frame.copy(link = LinkState.SCANNING))) as LongTextComplicationData
        assertThat(o.text.at(wall0)).isEqualTo("Detector offline")
        val n = factory.data(ComplicationKind.DOSE_RATE, ComplicationType.LONG_TEXT, model(f = null)) as LongTextComplicationData
        assertThat(n.text.at(wall0)).isEqualTo("No session")
        val e = factory.data(ComplicationKind.DOSE_RATE, ComplicationType.SHORT_TEXT, model(frame.copy(link = LinkState.DISCONNECTED))) as ShortTextComplicationData
        assertThat(e.text.at(wall0)).isEqualTo("–")
    }

    @Test fun liveTimelineTurnsStaleByItself() {
        val t = factory.timeline(ComplicationKind.DOSE_RATE, ComplicationType.SHORT_TEXT, model(), graceMs = 10_000)!!
        assertThat((t.defaultComplicationData as ShortTextComplicationData).text.at(wall0)).isEqualTo("0.124")
        val entry = t.timelineEntries.single()
        assertThat(entry.validity.start).isEqualTo(Instant.ofEpochMilli(wall0 + FreshnessRules.SILENT_MS + 10_000))
        assertThat((entry.complicationData as ShortTextComplicationData).text.at(wall0 + 60_000)).isEqualTo("–")
        // Nothing to switch to once it's already stale or ended.
        assertThat(factory.timeline(ComplicationKind.DOSE_RATE, ComplicationType.SHORT_TEXT, model(ageMs = 60_000), 10_000)!!.timelineEntries).isEmpty()
    }

    @Test fun cumulativeDoseTexts() {
        val s = factory.data(ComplicationKind.CUMULATIVE_DOSE, ComplicationType.SHORT_TEXT, model()) as ShortTextComplicationData
        assertThat(s.text.at(wall0)).isEqualTo("0.420")
        assertThat(s.title.at(wall0)).isEqualTo("μSv")
        val l = factory.data(ComplicationKind.CUMULATIVE_DOSE, ComplicationType.LONG_TEXT, model()) as LongTextComplicationData
        assertThat(l.text.at(wall0)).isEqualTo("Session 0.420 μSv · detector 118 μSv")
        assertThat(l.title.at(wall0)).isEqualTo("Alarm at 10.0 μSv")
        val r = factory.data(ComplicationKind.CUMULATIVE_DOSE, ComplicationType.RANGED_VALUE, model()) as RangedValueComplicationData
        assertThat(r.max).isEqualTo(10f)
        assertThat(r.value).isEqualTo(0.42f)
        assertThat(r.colorRamp).isNotNull()
        assertThat(r.title.at(wall0)).isEqualTo("μSv")
    }

    @Test fun oldDoseIsShownWithItsAge() {
        val s = factory.data(ComplicationKind.CUMULATIVE_DOSE, ComplicationType.SHORT_TEXT, model(ageMs = 300_000)) as ShortTextComplicationData
        assertThat(s.text.at(wall0 + 300_000)).isEqualTo("0.420")
        assertThat(s.title.at(wall0 + 300_000)).contains("5")
        // The age takes the title slot but the unit stays with the old value.
        assertThat(s.title.at(wall0 + 300_000)).endsWith("μSv")
        val g = factory.data(ComplicationKind.CUMULATIVE_DOSE, ComplicationType.RANGED_VALUE, model(ageMs = 300_000)) as RangedValueComplicationData
        assertThat(g.title.at(wall0 + 300_000)).endsWith("μSv")
        val l = factory.data(ComplicationKind.CUMULATIVE_DOSE, ComplicationType.LONG_TEXT, model(frame.copy(link = LinkState.DISCONNECTED), ageMs = 300_000)) as LongTextComplicationData
        assertThat(l.title.at(wall0 + 300_000)).endsWith("ago")
    }

    @Test fun cumulativeGaugeWithoutThresholdUsesTheNextDecade() {
        val r = factory.data(ComplicationKind.CUMULATIVE_DOSE, ComplicationType.RANGED_VALUE, states.getValue("huge dose no alarm")) as RangedValueComplicationData
        assertThat(r.max).isEqualTo(10_000f)
        assertThat(r.colorRamp).isNull()
        assertThat(ComplicationFactory.decadeCeiling(0.3f)).isEqualTo(1f)
        assertThat(ComplicationFactory.decadeCeiling(10f)).isEqualTo(10f)
        assertThat(ComplicationFactory.decadeCeiling(10.5f)).isEqualTo(100f)
        val big = factory.data(ComplicationKind.CUMULATIVE_DOSE, ComplicationType.SHORT_TEXT, states.getValue("huge dose no alarm")) as ShortTextComplicationData
        assertThat(big.text.at(wall0)).isEqualTo("4.32")
        assertThat(big.title.at(wall0)).isEqualTo("mSv")
    }

    /** Every kind answers every type stock watch faces (Samsung's included) ask for, with a description for TalkBack. */
    @Test fun everyKindSupportsEveryStockType() {
        for (kind in ComplicationKind.entries) {
            for (type in listOf(
                ComplicationType.SHORT_TEXT, ComplicationType.LONG_TEXT, ComplicationType.RANGED_VALUE,
                ComplicationType.MONOCHROMATIC_IMAGE, ComplicationType.SMALL_IMAGE,
            )) {
                for ((name, m) in states) {
                    val d = factory.data(kind, type, m)
                    assertWithMessage("$kind $type $name").that(d).isNotNull()
                    assertThat(d!!.type).isEqualTo(type)
                }
            }
        }
        assertThat(factory.supports(ComplicationKind.CUMULATIVE_DOSE, ComplicationType.GOAL_PROGRESS)).isTrue()
        assertThat(factory.supports(ComplicationKind.DOSE_RATE, ComplicationType.GOAL_PROGRESS)).isFalse()
        assertThat(factory.supports(ComplicationKind.STATUS, ComplicationType.PHOTO_IMAGE)).isFalse()
    }

    @Test fun shortTextAndGaugeTextAreAtMostThreeSignificantDigits() {
        for (dose in listOf(0.0123f, 0.999f, 9.995f, 99.95f, 999.5f, 1234f, 12_345f, 1_234_567f)) {
            for (cps in listOf(false, true)) {
                val m = model(frame.copy(doseRateMicroSvH = dose, cps = dose * 5, sessionDoseMicroSv = dose, deviceDoseMicroSv = dose), heroCps = cps)
                for (kind in listOf(ComplicationKind.DOSE_RATE, ComplicationKind.CUMULATIVE_DOSE)) {
                    val short = factory.data(kind, ComplicationType.SHORT_TEXT, m) as ShortTextComplicationData
                    val gauge = factory.data(kind, ComplicationType.RANGED_VALUE, m) as RangedValueComplicationData
                    for (t in listOf(short.text.at(wall0), gauge.text!!.at(wall0))) {
                        assertWithMessage("$kind $dose '$t'").that(t.length).isAtMost(5)
                        assertWithMessage("$kind $dose '$t'").that(t.filter { it.isDigit() }.trimStart('0').length).isAtMost(3)
                    }
                }
            }
        }
    }

    @Test fun goalProgressIsTheSessionDoseAgainstItsAlarm() {
        val g = factory.data(ComplicationKind.CUMULATIVE_DOSE, ComplicationType.GOAL_PROGRESS, model()) as GoalProgressComplicationData
        assertThat(g.value).isEqualTo(0.42f)
        assertThat(g.targetValue).isEqualTo(10f)
        assertThat(g.text!!.at(wall0)).isEqualTo("0.420")
        assertThat(g.title!!.at(wall0)).isEqualTo("μSv")
    }

    @Test fun statusIconFormsFollowTheLevel() {
        val calm = factory.data(ComplicationKind.STATUS, ComplicationType.MONOCHROMATIC_IMAGE, model()) as MonochromaticImageComplicationData
        val warn = factory.data(ComplicationKind.STATUS, ComplicationType.MONOCHROMATIC_IMAGE, model(frame.copy(alarm = AlarmLevel.WARNING))) as MonochromaticImageComplicationData
        assertThat(calm.contentDescription!!.at(wall0)).isEqualTo("FieldTick status")
        assertThat(warn.contentDescription!!.at(wall0)).contains("Warning")
    }

    @Test fun previewDataExistsForEveryType() {
        for (kind in ComplicationKind.entries) for (type in types.filter { factory.supports(kind, it) }) {
            assertThat(factory.preview(kind, type)!!.check().type).isEqualTo(type)
        }
    }

    @Test fun czechTexts() {
        val cs = Locale.forLanguageTag("cs-CZ")
        val config = android.content.res.Configuration(context.resources.configuration).apply { setLocale(cs) }
        val csContext = context.createConfigurationContext(config)
        val f = ComplicationFactory(csContext, tapAction = null, locale = cs)
        val l = f.data(ComplicationKind.CUMULATIVE_DOSE, ComplicationType.LONG_TEXT, model()) as LongTextComplicationData
        assertThat(l.text.getTextAt(csContext.resources, Instant.ofEpochMilli(wall0)).toString()).isEqualTo("Dávka 0,420 μSv · detektor 118 μSv")
    }

    /** Persistence round trip through the real services: a frame survives the process (in-memory state reset). */
    @Test fun servicesReadThePersistedSnapshotAfterAProcessRestart() = runBlocking {
        WatchPrefs.get(context).setHeroCps(false)
        Surfaces.onFrame(context, frame.copy(timestampMs = System.currentTimeMillis()))
        Surfaces.resetForTest() // "process death": only SharedPreferences remain
        val rate = Robolectric.buildService(DoseRateComplicationService::class.java).create().get()
        val t = rate.onComplicationRequest(ComplicationRequest(7, ComplicationType.SHORT_TEXT, false))!!
        assertThat((t.defaultComplicationData as ShortTextComplicationData).text.at(System.currentTimeMillis())).isEqualTo("0.124")
        val dose = Robolectric.buildService(CumulativeDoseComplicationService::class.java).create().get()
        val d = dose.onComplicationRequest(ComplicationRequest(8, ComplicationType.LONG_TEXT, false))!!
        assertThat((d.defaultComplicationData as LongTextComplicationData).text.at(System.currentTimeMillis())).contains("118")
        val status = Robolectric.buildService(StatusComplicationService::class.java).create().get()
        val st = status.onComplicationRequest(ComplicationRequest(9, ComplicationType.SHORT_TEXT, false))!!
        // The demo frame is not recording: the short status is the detector battery.
        assertThat((st.defaultComplicationData as ShortTextComplicationData).text.at(System.currentTimeMillis())).isEqualTo("80%")
        assertThat(rate.onComplicationRequest(ComplicationRequest(7, ComplicationType.PHOTO_IMAGE, false))).isNull()
    }

    /** Frames keep coming but repeat one reading (same timestamp): the surfaces stop calling it live. */
    @Test fun frozenReadingFromThePhoneIsNotLive() {
        val f = frame.copy(timestampMs = 1_234_567L)
        Surfaces.onFrame(context, f)
        assertThat(Surfaces.model(context).status).isEqualTo(SurfaceStatus.LIVE)
        repeat(16) {
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
            Surfaces.onFrame(context, f)
        }
        assertThat(Surfaces.model(context).status).isEqualTo(SurfaceStatus.DETECTOR_OFFLINE)
        // A new reading is live again at once.
        Surfaces.onFrame(context, f.copy(timestampMs = 1_235_567L))
        assertThat(Surfaces.model(context).status).isEqualTo(SurfaceStatus.LIVE)
    }

    @Test fun stateLabelsCoverEveryStatus() {
        // Guard against a new SurfaceStatus without texts.
        assertThat(states.values.map { it.status }.toSet()).containsExactlyElementsIn(SurfaceStatus.entries)
    }
}
