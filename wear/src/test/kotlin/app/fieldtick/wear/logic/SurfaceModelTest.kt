package app.fieldtick.wear.logic

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.wearbridge.LiveFrame
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test

class SurfaceModelTest {
    private val frame = LiveFrame(
        timestampMs = 1_766_000_000_000, doseRateMicroSvH = 0.124f, cps = 21.3f, cpsErrPct = 8f, backgroundRatio = 1.4f,
        link = LinkState.CONNECTED, alarm = AlarmLevel.NONE, deviceBatteryPct = 80, muted = false,
        sessionDoseMicroSv = 0.42f, deviceDoseMicroSv = 118f, sessionDoseAlarmMicroSv = 10f,
    )
    private val wall0 = 1_766_000_000_000L
    private val el0 = 50_000_000L

    private fun model(f: LiveFrame = frame, ageMs: Long, heroCps: Boolean = false) =
        SurfaceRules.model(FrameSnapshot(f, wall0, el0), wall0 + ageMs, el0 + ageMs, heroCps)

    // ---- Status mapping ------------------------------------------------------------------------------------

    @Test fun noSnapshotIsNoData() {
        val m = SurfaceRules.model(null, wall0, el0, heroCps = false)
        assertThat(m.status).isEqualTo(SurfaceStatus.NO_DATA)
        assertThat(m.showsRate).isFalse()
        assertThat(m.hasSessionDose).isFalse()
        assertThat(m.staleAtWallMs).isNull()
    }

    @Test fun freshFrameIsLiveWithEverything() {
        val m = model(ageMs = 1_000)
        assertThat(m.status).isEqualTo(SurfaceStatus.LIVE)
        assertThat(m.showsRate).isTrue()
        assertThat(m.doseRate).isEqualTo(0.124f)
        assertThat(m.sessionDoseCurrent).isTrue()
        assertThat(m.deviceDose).isEqualTo(118f)
        assertThat(m.sessionDoseAlarm).isEqualTo(10f)
        // Stale point = receipt + SILENT_MS, expressed in wall time.
        assertThat(m.staleAtWallMs).isEqualTo(wall0 + FreshnessRules.SILENT_MS)
    }

    @Test fun lateFrameIsLaggingButStillShown() {
        val m = model(ageMs = 8_000)
        assertThat(m.status).isEqualTo(SurfaceStatus.LAGGING)
        assertThat(m.showsRate).isTrue()
        assertThat(m.staleAtWallMs).isEqualTo(wall0 + FreshnessRules.SILENT_MS)
    }

    @Test fun silentPhoneIsStaleAndHidesTheRateButKeepsDoses() {
        val m = model(ageMs = 16_000)
        assertThat(m.status).isEqualTo(SurfaceStatus.STALE)
        assertThat(m.showsRate).isFalse()
        assertThat(m.doseRate.isNaN()).isTrue()
        assertThat(m.cps.isNaN()).isTrue()
        assertThat(m.level).isEqualTo(AlarmLevel.CONNECTION_LOST)
        assertThat(m.hasSessionDose).isTrue()
        assertThat(m.sessionDoseCurrent).isFalse()
        assertThat(m.staleAtWallMs).isNull()
    }

    @Test fun detectorOfflineHasNoRateButACurrentSessionDose() {
        val m = model(frame.copy(link = LinkState.RECONNECTING), ageMs = 1_000)
        assertThat(m.status).isEqualTo(SurfaceStatus.DETECTOR_OFFLINE)
        assertThat(m.showsRate).isFalse()
        assertThat(m.sessionDoseCurrent).isTrue()
        assertThat(m.staleAtWallMs).isNotNull()
    }

    @Test fun endedSessionKeepsTheFinalDoseAsHistory() {
        val m = model(frame.copy(link = LinkState.DISCONNECTED), ageMs = 1_000)
        assertThat(m.status).isEqualTo(SurfaceStatus.ENDED)
        assertThat(m.showsRate).isFalse()
        assertThat(m.level).isEqualTo(AlarmLevel.NONE)
        assertThat(m.hasSessionDose).isTrue()
        assertThat(m.sessionDoseCurrent).isFalse()
        assertThat(m.staleAtWallMs).isNull()
    }

    @Test fun alarmLevelIsCarriedWhileLive() {
        assertThat(model(frame.copy(alarm = AlarmLevel.WARNING), ageMs = 0).level).isEqualTo(AlarmLevel.WARNING)
    }

    @Test fun asStaleTurnsALiveModelIntoTheStaleOneAndLeavesOthersAlone() {
        val live = model(ageMs = 0)
        val stale = live.asStale()
        assertThat(stale.status).isEqualTo(SurfaceStatus.STALE)
        assertThat(stale.showsRate).isFalse()
        assertThat(stale.sessionDose).isEqualTo(live.sessionDose)
        assertThat(stale.staleAtWallMs).isNull()
        assertThat(stale.pushKey).isEqualTo(model(ageMs = 20_000).pushKey)
        val ended = model(frame.copy(link = LinkState.DISCONNECTED), ageMs = 0)
        assertThat(ended.asStale()).isEqualTo(ended)
    }

    @Test fun pushKeyChangesWithStatusLevelAndUnit() {
        val a = model(ageMs = 0)
        assertThat(model(ageMs = 2_000).pushKey).isEqualTo(a.pushKey)
        assertThat(model(ageMs = 6_000).pushKey).isNotEqualTo(a.pushKey)
        assertThat(model(frame.copy(alarm = AlarmLevel.NOTICE), ageMs = 0).pushKey).isNotEqualTo(a.pushKey)
        assertThat(model(ageMs = 0, heroCps = true).pushKey).isNotEqualTo(a.pushKey)
    }

    // ---- Age -----------------------------------------------------------------------------------------------

    @Test fun ageUsesTheLargerClockDeltaOnTheSameBoot() {
        val s = FrameSnapshot(frame, wall0, el0)
        assertThat(s.ageMs(wall0 + 3_000, el0 + 3_000)).isEqualTo(3_000)
        // Wall clock set back by NTP: elapsed still says 3 s.
        assertThat(s.ageMs(wall0 - 60_000, el0 + 3_000)).isEqualTo(3_000)
        // Rebooted long ago, elapsed has since passed the stored value: wall time tells the truth.
        assertThat(s.ageMs(wall0 + 6 * 3_600_000L, el0 + 1_000)).isEqualTo(6 * 3_600_000L)
    }

    @Test fun ageAfterARebootUsesWallTime() {
        val s = FrameSnapshot(frame, wall0, el0, bootCount = 7)
        assertThat(s.ageMs(wall0 + 120_000, 5_000, nowBootCount = 8)).isEqualTo(120_000)
        // Clock behind the receipt time after a reboot: nothing proves the data is recent.
        assertThat(s.ageMs(wall0 - 5_000, 5_000, nowBootCount = 8)).isEqualTo(Long.MAX_VALUE)
        // New uptime already past the old elapsed stamp: the boot count still tells them apart.
        assertThat(s.ageMs(wall0 + 600_000, el0 + 1_000, nowBootCount = 8)).isEqualTo(600_000)
        assertThat(s.ageMs(wall0 - 1_000, el0 + 1_000, nowBootCount = 8)).isEqualTo(Long.MAX_VALUE)
        // Same boot: elapsed is trusted even if the wall clock was set back.
        assertThat(s.ageMs(wall0 - 60_000, el0 + 2_000, nowBootCount = 7)).isEqualTo(2_000)
    }

    @Test fun frozenReadingIsNotLiveEvenWithFreshFrames() {
        // Frames arrive every second but carry a reading that has not changed for 20 s.
        val snap = FrameSnapshot(frame, wall0, el0, readingAgeAtReceiptMs = 20_000)
        val m = SurfaceRules.model(snap, wall0 + 500, el0 + 500, heroCps = false)
        assertThat(m.status).isEqualTo(SurfaceStatus.DETECTOR_OFFLINE)
        assertThat(m.showsRate).isFalse()
        // 8 s old reading: still shown, but delayed, and it stops being current 7 s from now.
        val lag = SurfaceRules.model(FrameSnapshot(frame, wall0, el0, readingAgeAtReceiptMs = 8_000), wall0, el0, heroCps = false)
        assertThat(lag.status).isEqualTo(SurfaceStatus.LAGGING)
        assertThat(lag.ageMs).isEqualTo(8_000)
        assertThat(lag.staleAtWallMs).isEqualTo(wall0 + FreshnessRules.SILENT_MS - 8_000)
        assertThat(snap.readingAgeMs(wall0 + 1_000, el0 + 1_000)).isEqualTo(21_000)
    }

    @Test fun unreachablePhoneMakesDataStaleAfterTheLagLimit() {
        val snap = FrameSnapshot(frame, wall0, el0)
        val m = SurfaceRules.model(snap, wall0 + 6_000, el0 + 6_000, heroCps = false, phoneReachable = false)
        assertThat(m.status).isEqualTo(SurfaceStatus.STALE)
        val early = SurfaceRules.model(snap, wall0 + 1_000, el0 + 1_000, heroCps = false, phoneReachable = false)
        assertThat(early.status).isEqualTo(SurfaceStatus.LIVE)
        assertThat(early.staleAtWallMs).isEqualTo(wall0 + FreshnessRules.LAG_MS)
    }

    @Test fun rebootedWatchShowsOldDataAsStale() {
        val m = SurfaceRules.model(FrameSnapshot(frame, wall0, el0), wall0 + 600_000, 10_000, heroCps = false)
        assertThat(m.status).isEqualTo(SurfaceStatus.STALE)
    }

    // ---- Snapshot codec ------------------------------------------------------------------------------------

    @Test fun snapshotRoundTrips() {
        val s = FrameSnapshot(frame.copy(alarm = AlarmLevel.DANGER, alarmAcknowledged = true), wall0, el0, bootCount = 42)
        assertThat(FrameSnapshot.decode(s.encode())).isEqualTo(s)
        val frozen = s.copy(readingAgeAtReceiptMs = 9_000)
        assertThat(FrameSnapshot.decode(frozen.encode())).isEqualTo(frozen)
        val noBoot = s.copy(bootCount = null)
        assertThat(FrameSnapshot.decode(noBoot.encode())).isEqualTo(noBoot)
    }

    @Test fun snapshotRejectsGarbage() {
        val b64 = java.util.Base64.getEncoder().encodeToString(frame.encode())
        val old = "v2;1;2;;$b64"
        for (bad in listOf(null, "", "v3", old, "v4;1;2;;0;$b64", "v3;x;2;;0;$b64", "v3;1;2;;0;!!!", "v3;1;2;;0;AA==",
            "v3;1;2;b;0;$b64", "v3;1;2;;-5;$b64", "v3;1;2;;x;$b64", "v3;1;2;3")) {
            assertThat(FrameSnapshot.decode(bad)).isNull()
        }
    }

    // ---- Gauges --------------------------------------------------------------------------------------------

    @Test fun gaugeIsLogarithmicAndClamped() {
        assertThat(SurfaceRules.gaugeFraction(Float.NaN)).isEqualTo(0f)
        assertThat(SurfaceRules.gaugeFraction(0.01f)).isEqualTo(0f)
        assertThat(SurfaceRules.gaugeFraction(1_000f)).isEqualTo(1f)
        val a = SurfaceRules.gaugeFraction(0.1f)
        val b = SurfaceRules.gaugeFraction(1f)
        val c = SurfaceRules.gaugeFraction(10f)
        assertThat(b - a).isWithin(1e-4f).of(c - b) // equal steps per decade
    }

    @Test fun doseFractionNeedsAThreshold() {
        assertThat(SurfaceRules.doseFraction(5f, Float.NaN)).isNull()
        assertThat(SurfaceRules.doseFraction(5f, 0f)).isNull()
        assertThat(SurfaceRules.doseFraction(5f, 10f)).isEqualTo(0.5f)
        assertThat(SurfaceRules.doseFraction(50f, 10f)).isEqualTo(1f)
        assertThat(SurfaceRules.doseFraction(Float.NaN, 10f)).isEqualTo(0f)
    }

    // ---- Rate limiting and persistence policy --------------------------------------------------------------

    @Test fun pushLimiterAllowsOnePushPerIntervalUnlessTheKeyChanges() {
        val l = PushLimiter(10_000)
        val k = PushKey(SurfaceStatus.LIVE, AlarmLevel.NONE, false)
        assertThat(l.offer(k, 0)).isTrue()
        assertThat(l.offer(k, 1_000)).isFalse()
        assertThat(l.offer(k, 9_999)).isFalse()
        assertThat(l.offer(k, 10_000)).isTrue()
        // Alarm level change: immediate.
        assertThat(l.offer(k.copy(level = AlarmLevel.WARNING), 10_500)).isTrue()
        assertThat(l.offer(k.copy(level = AlarmLevel.WARNING), 11_000)).isFalse()
        // Staleness transition: immediate.
        assertThat(l.offer(k.copy(status = SurfaceStatus.STALE), 11_500)).isTrue()
        // Per-call interval (screen off).
        assertThat(l.offer(k.copy(status = SurfaceStatus.STALE), 30_000, minIntervalMs = 60_000)).isFalse()
        l.reset()
        assertThat(l.offer(k.copy(status = SurfaceStatus.STALE), 30_001)).isTrue()
    }

    @Test fun persistPolicyWritesStateChangesAtOnceAndValuesEveryFiveSeconds() {
        val p = PersistPolicy(5_000)
        assertThat(p.offer(frame, 0)).isTrue() // first: synchronous
        assertThat(p.offer(frame, 1_000)).isNull()
        assertThat(p.offer(frame, 5_000)).isFalse() // periodic: async
        assertThat(p.offer(frame.copy(alarm = AlarmLevel.WARNING), 5_100)).isTrue()
        assertThat(p.offer(frame.copy(alarm = AlarmLevel.WARNING, alarmAcknowledged = true), 5_200)).isTrue()
        assertThat(p.offer(frame.copy(link = LinkState.DISCONNECTED), 5_300)).isTrue()
    }

    // ---- Formatting ----------------------------------------------------------------------------------------

    @Test fun heroFollowsTheUnitPreference() {
        val m = model(ageMs = 0)
        assertThat(SurfaceFormat.hero(m, Locale.US)).isEqualTo(Quantity("0.124", "μSv/h"))
        assertThat(SurfaceFormat.secondary(m, Locale.US)).isEqualTo(Quantity("21.3", "cps"))
        val c = model(ageMs = 0, heroCps = true)
        assertThat(SurfaceFormat.hero(c, Locale.US)).isEqualTo(Quantity("21.3", "cps"))
        assertThat(SurfaceFormat.rateLine(m, Locale.US)).isEqualTo("0.124 μSv/h · 21.3 cps")
        assertThat(SurfaceFormat.cpsWithError(m, Locale.US)).isEqualTo("21.3 cps ±8%")
    }

    @Test fun czechUsesADecimalComma() {
        assertThat(SurfaceFormat.hero(model(ageMs = 0), Locale.forLanguageTag("cs-CZ")).value).isEqualTo("0,124")
        assertThat(SurfaceFormat.dose(3.4f, Locale.forLanguageTag("sk-SK")).value).isEqualTo("3,40")
    }

    @Test fun staleRateRendersAsDash() {
        val m = model(ageMs = 60_000)
        assertThat(SurfaceFormat.hero(m, Locale.US).value).isEqualTo("–")
    }

    @Test fun doseSwitchesToMilliSievertAboveAThousand() {
        assertThat(SurfaceFormat.dose(0.42f, Locale.US)).isEqualTo(Quantity("0.420", "μSv"))
        assertThat(SurfaceFormat.dose(118f, Locale.US)).isEqualTo(Quantity("118", "μSv"))
        assertThat(SurfaceFormat.dose(1_234f, Locale.US)).isEqualTo(Quantity("1.23", "mSv"))
        assertThat(SurfaceFormat.dose(Float.NaN, Locale.US).value).isEqualTo("–")
    }

    @Test fun shortTextsFitTheSevenCharacterSlot() {
        for (v in listOf(0.001f, 0.124f, 9.99f, 99.9f, 999f, 12_345f)) {
            val m = model(frame.copy(doseRateMicroSvH = v, cps = v * 170), ageMs = 0)
            assertThat(SurfaceFormat.fitsShortText(SurfaceFormat.hero(m, Locale.US).value)).isTrue()
            assertThat(SurfaceFormat.fitsShortText(SurfaceFormat.hero(m.copy(heroCps = true), Locale.US).value)).isTrue()
            assertThat(SurfaceFormat.fitsShortText(SurfaceFormat.dose(v * 100, Locale.US).value)).isTrue()
        }
    }
}
