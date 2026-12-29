package app.fieldtick.wearbridge

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AnnounceItem
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.LinkState
import app.fieldtick.model.Trend
import app.fieldtick.model.WatchSpeakerMode
import com.google.common.truth.Truth.assertThat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Test

/**
 * The phone and the watch are installed separately and may run different builds, so everything that crosses
 * the Data Layer is pinned here: paths, enum ordinals, sizes and golden bytes. If one of these tests fails, the
 * change breaks a paired device running the other build — append a field/value instead.
 */
class WearContractTest {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private val sample = LiveFrame(
        timestampMs = 1_766_000_000_123, doseRateMicroSvH = 0.42f, cps = 33.5f, cpsErrPct = 4.25f, backgroundRatio = 1.75f,
        link = LinkState.CONNECTED, alarm = AlarmLevel.WARNING, deviceBatteryPct = 87, muted = true, sigma = 4.5f,
        trend = Trend.RISING, sessionDoseMicroSv = 12.5f, recording = true, rockProgress = 0.25f,
    )

    /** Bytes written by the revision-2 encoder (captured before revision 3; independently computed with Python struct). */
    private val goldenR2 = "027b7ccd2d9b0100003d0ad73e00000642000088400000e03f03025701000090400200004841010000803e"

    // ---- Paths ---------------------------------------------------------------------------------------------

    @Test fun pathsArePinned() {
        assertThat(WearPaths.LIVE).isEqualTo("/fieldtick/live")
        assertThat(WearPaths.ALARM).isEqualTo("/fieldtick/alarm")
        assertThat(WearPaths.ALARM_TEST).isEqualTo("/fieldtick/alarm_test")
        assertThat(WearPaths.PING).isEqualTo("/fieldtick/ping")
        assertThat(WearPaths.PONG).isEqualTo("/fieldtick/pong")
        assertThat(WearPaths.ACTION).isEqualTo("/fieldtick/action")
        assertThat(WearPaths.GUARD).isEqualTo("/fieldtick/guard")
        assertThat(WearPaths.OPEN).isEqualTo("/fieldtick/open")
        assertThat(WearPaths.WATCH_SETTINGS).isEqualTo("/fieldtick/watch_settings")
        assertThat(WearPaths.OPEN_APP_URI).isEqualTo("fieldtick://watch/open")
        assertThat(WearPaths.PHONE_CAPABILITY).isEqualTo("fieldtick_phone")
        assertThat(WearPaths.WATCH_CAPABILITY).isEqualTo("fieldtick_watch")
    }

    @Test fun everyMessagePathIsUnderTheWatchManifestPrefix() {
        // The watch's WearableListenerService filters on pathPrefix="/fieldtick".
        listOf(WearPaths.LIVE, WearPaths.ALARM, WearPaths.ALARM_TEST, WearPaths.PING, WearPaths.OPEN, WearPaths.WATCH_SETTINGS).forEach {
            assertThat(it).startsWith(WearPaths.PREFIX + "/")
        }
    }

    // ---- Enum ordinals (the wire format) -------------------------------------------------------------------

    @Test fun enumOrdinalsArePinned() {
        assertThat(AlarmLevel.entries.map { it.name to it.ordinal }).containsExactly(
            "NONE" to 0, "NOTICE" to 1, "WARNING" to 2, "DANGER" to 3, "CONNECTION_LOST" to 4,
        ).inOrder()
        assertThat(LinkState.entries.map { it.name to it.ordinal }).containsExactly(
            "DISCONNECTED" to 0, "SCANNING" to 1, "CONNECTING" to 2, "CONNECTED" to 3, "RECONNECTING" to 4, "NO_DATA" to 5,
        ).inOrder()
        assertThat(Trend.entries.map { it.name to it.ordinal }).containsExactly(
            "FALLING" to 0, "STEADY" to 1, "RISING" to 2,
        ).inOrder()
        assertThat(WatchAction.entries.map { it.name to it.ordinal }).containsExactly(
            "ANNOUNCE" to 0, "MUTE_TOGGLE" to 1, "MARK_FIND" to 2, "ACK_ALARM" to 3, "SET_BACKGROUND" to 4,
            "LOCATOR_BEEP" to 5, "TOGGLE_RECORDING" to 6, "START_ROCK_MEASUREMENT" to 7, "EXIT_PINPOINT" to 8,
        ).inOrder()
        assertThat(GuardStatus.entries.map { it.name to it.ordinal }).containsExactly(
            "IDLE" to 0, "RUNNING" to 1, "REFUSED" to 2, "STOPPED_BY_USER" to 3, "AUTO_STOPPED" to 4,
        ).inOrder()
        assertThat(WatchSpeakerMode.entries.map { it.name to it.ordinal }).containsExactly(
            "OFF" to 0, "ALARMS" to 1, "ALARMS_AND_READINGS" to 2, "EVERYTHING" to 3,
        ).inOrder()
        assertThat(AnnounceItem.entries.map { it.name to it.ordinal }).containsExactly(
            "DOSE_RATE" to 0, "CPS" to 1, "BACKGROUND_RATIO" to 2, "TREND" to 3, "SESSION_DOSE" to 4,
        ).inOrder()
        assertThat(DoseRateUnit.entries.map { it.name to it.ordinal }).containsExactly(
            "MICRO_SV_H" to 0, "NANO_SV_H" to 1, "MICRO_R_H" to 2,
        ).inOrder()
    }

    // ---- LiveFrame -----------------------------------------------------------------------------------------

    @Test fun sizesArePinned() {
        assertThat(LiveFrame.VERSION).isEqualTo(2.toByte())
        assertThat(LiveFrame.SIZE_R2).isEqualTo(43)
        assertThat(LiveFrame.SIZE_R3).isEqualTo(44)
        assertThat(LiveFrame.SIZE).isEqualTo(52)
        assertThat(LiveFrame.REVISION).isEqualTo(5)
        assertThat(LiveFrame.SIZE_R5).isEqualTo(60)
        assertThat(sample.encode()).hasLength(LiveFrame.SIZE)
        // Far below the Data Layer message limit (100 KB) and cheap at 1 Hz.
    }

    /** NaN as written by ByteBuffer.putFloat (raw bits 0x7fc00000, little-endian). */
    private val nanLe = "0000c07f"

    @Test fun r4EncodingIsTheGoldenR2PrefixPlusFlagsPlusDoses() {
        assertThat(hex(sample.encode())).isEqualTo(goldenR2 + "00" + nanLe + nanLe)
        assertThat(hex(sample.copy(alarmAcknowledged = false).encode())).isEqualTo(goldenR2 + "01" + nanLe + nanLe)
        assertThat(hex(sample.copy(alarmAcknowledged = true).encode())).isEqualTo(goldenR2 + "03" + nanLe + nanLe)
        // 123.5f = 0x42f70000, 10f = 0x41200000 (little-endian).
        assertThat(hex(sample.copy(deviceDoseMicroSv = 123.5f, sessionDoseAlarmMicroSv = 10f).encode()))
            .isEqualTo(goldenR2 + "00" + "0000f742" + "00002041")
    }

    @Test fun r3FrameFromAnOlderPhoneDecodesWithUnknownDoses() {
        val f = LiveFrame.decode(unhex(goldenR2 + "03"))!!
        assertThat(f.alarmAcknowledged).isTrue()
        assertThat(f.deviceDoseMicroSv.isNaN()).isTrue()
        assertThat(f.sessionDoseAlarmMicroSv.isNaN()).isTrue()
        assertThat(f).isEqualTo(sample.copy(alarmAcknowledged = true))
    }

    @Test fun partialR4TailIsIgnoredFieldByField() {
        // 44 + 4 bytes: device dose present, threshold missing. 44 + 2: neither float complete.
        val full = sample.copy(deviceDoseMicroSv = 5f, sessionDoseAlarmMicroSv = 10f).encode()
        val one = LiveFrame.decode(full.copyOf(LiveFrame.SIZE_R3 + 4))!!
        assertThat(one.deviceDoseMicroSv).isEqualTo(5f)
        assertThat(one.sessionDoseAlarmMicroSv.isNaN()).isTrue()
        val none = LiveFrame.decode(full.copyOf(LiveFrame.SIZE_R3 + 2))!!
        assertThat(none.deviceDoseMicroSv.isNaN()).isTrue()
    }

    @Test fun r4RoundTripsDoses() {
        for (d in listOf(Float.NaN, 0f, 0.004f, 3.25f, 12_345.5f)) {
            for (t in listOf(Float.NaN, 10f)) {
                val f = sample.copy(deviceDoseMicroSv = d, sessionDoseAlarmMicroSv = t)
                val back = LiveFrame.decode(f.encode())!!
                assertThat(back).isEqualTo(f)
                if (d.isNaN()) assertThat(back.deviceDoseMicroSv.isNaN()).isTrue() else assertThat(back.deviceDoseMicroSv).isEqualTo(d)
            }
        }
    }

    @Test fun r2FrameFromAnOlderPhoneDecodes() {
        val f = LiveFrame.decode(unhex(goldenR2))!!
        assertThat(f).isEqualTo(sample)
        assertThat(f.alarmAcknowledged).isNull()
    }

    @Test fun surveyEpochTailRoundTripsAndLegacyFramesRemainValid() {
        val f = sample.copy(surveyEpoch = 42L)
        assertThat(f.encode()).hasLength(LiveFrame.SIZE_R5)
        assertThat(LiveFrame.decode(f.encode())).isEqualTo(f)
        assertThat(LiveFrame.decode(sample.encode())!!.surveyEpoch).isNull()
        // A revision-2 decoder only checks the major version and the original minimum size.
        assertThat(f.encode().size >= LiveFrame.SIZE_R2 && f.encode()[0] == LiveFrame.VERSION).isTrue()
    }

    @Test fun r3RoundTripsEveryAckState() {
        for (ack in listOf(null, false, true)) {
            val f = sample.copy(alarmAcknowledged = ack)
            assertThat(LiveFrame.decode(f.encode())).isEqualTo(f)
        }
    }

    /** Re-implements the revision-2 watch decoder's acceptance rule and field reads (an older watch build). */
    @Test fun r4FrameIsAcceptedByTheR2Decoder() {
        val bytes = sample.copy(alarmAcknowledged = true, deviceDoseMicroSv = 7f).encode()
        assertThat(bytes.size >= 43 && bytes[0] == 2.toByte()).isTrue()
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        b.get()
        assertThat(b.long).isEqualTo(sample.timestampMs)
        assertThat(b.float).isEqualTo(sample.doseRateMicroSvH)
        b.position(25)
        assertThat(b.get().toInt()).isEqualTo(LinkState.CONNECTED.ordinal)
        assertThat(b.get().toInt()).isEqualTo(AlarmLevel.WARNING.ordinal)
        b.position(39)
        assertThat(b.float).isEqualTo(sample.rockProgress)
    }

    /** Re-implements the revision-3 decoder: r2 fields, then the flags byte, then ignore the rest. */
    @Test fun r4FrameIsAcceptedByTheR3Decoder() {
        val bytes = sample.copy(alarmAcknowledged = true, deviceDoseMicroSv = 7f, sessionDoseAlarmMicroSv = 10f).encode()
        assertThat(bytes.size >= 43 && bytes[0] == 2.toByte()).isTrue()
        val flags = bytes[LiveFrame.SIZE_R2].toInt() and 0xFF
        assertThat(flags and LiveFrame.FLAG_ACK_KNOWN).isNotEqualTo(0)
        assertThat(flags and LiveFrame.FLAG_ACKED).isNotEqualTo(0)
    }

    @Test fun futureRevisionsAreForwardCompatible() {
        // A later revision may set reserved flag bits and append bytes: known fields still decode.
        val bytes = sample.copy(alarmAcknowledged = true).encode() + byteArrayOf(0x7F, 0x01, 0x02)
        bytes[LiveFrame.SIZE_R2] = (bytes[LiveFrame.SIZE_R2].toInt() or 0xF0).toByte()
        val f = LiveFrame.decode(bytes)!!
        assertThat(f).isEqualTo(sample.copy(alarmAcknowledged = true))
    }

    @Test fun unknownMajorVersionsAndTruncatedFramesAreRejected() {
        val bytes = sample.encode()
        for (v in listOf(0, 1, 3, 99, -1)) {
            val copy = bytes.copyOf()
            copy[0] = v.toByte()
            assertThat(LiveFrame.decode(copy)).isNull()
        }
        assertThat(LiveFrame.decode(ByteArray(0))).isNull()
        assertThat(LiveFrame.decode(bytes.copyOf(LiveFrame.SIZE_R2 - 1))).isNull()
    }

    @Test fun unknownEnumOrdinalsFallBackSafely() {
        val bytes = sample.encode()
        bytes[25] = 42 // link
        bytes[26] = 42 // alarm
        bytes[33] = 42 // trend
        val f = LiveFrame.decode(bytes)!!
        assertThat(f.link).isEqualTo(LinkState.DISCONNECTED)
        assertThat(f.alarm).isEqualTo(AlarmLevel.NONE)
        assertThat(f.trend).isEqualTo(Trend.STEADY)
    }

    @Test fun nanAndUnknownsRoundTrip() {
        val f = LiveFrame(0, Float.NaN, Float.NaN, Float.NaN, Float.NaN, LinkState.NO_DATA, AlarmLevel.NONE, -1, false)
        val d = LiveFrame.decode(f.encode())!!
        assertThat(d.doseRateMicroSvH.isNaN()).isTrue()
        assertThat(d.backgroundRatio.isNaN()).isTrue()
        assertThat(d.sigma.isNaN()).isTrue()
        assertThat(d.sessionDoseMicroSv.isNaN()).isTrue()
        assertThat(d.deviceBatteryPct).isEqualTo(-1)
        assertThat(d.rockProgress).isEqualTo(-1f)
    }

    @Test fun batteryIsClampedToItsByte() {
        assertThat(LiveFrame.decode(sample.copy(deviceBatteryPct = 250).encode())!!.deviceBatteryPct).isEqualTo(100)
        assertThat(LiveFrame.decode(sample.copy(deviceBatteryPct = -7).encode())!!.deviceBatteryPct).isEqualTo(-1)
    }

    // ---- AlarmMessage --------------------------------------------------------------------------------------

    @Test fun alarmMessageLayoutIsPinned() {
        assertThat(hex(AlarmMessage(AlarmLevel.DANGER, "Hi").encode())).isEqualTo("034869")
        assertThat(AlarmMessage.decode(byteArrayOf(2))).isEqualTo(AlarmMessage(AlarmLevel.WARNING, ""))
        assertThat(AlarmMessage.decode(byteArrayOf(9, 0x41))).isNull()
        assertThat(AlarmMessage.decode(ByteArray(0))).isNull()
    }

    @Test fun alarmTestUsesTheAlarmMessageLayoutOnItsOwnPath() {
        // Same bytes as an alarm, distinguished only by the path (so the watch never enters its alarm state).
        assertThat(WearPaths.ALARM_TEST).isNotEqualTo(WearPaths.ALARM)
        assertThat(WearPaths.ALARM_TEST).doesNotContain(WearPaths.ALARM + "/") // not a sub-path of ALARM
        val m = AlarmMessage(AlarmLevel.WARNING, "Test alarm")
        assertThat(AlarmMessage.decode(m.encode())).isEqualTo(m)
    }

    @Test fun epochTaggedAlarmRoundTripsWithoutChangingLegacyLayout() {
        val m = AlarmMessage(AlarmLevel.DANGER, "Nebezpečí", surveyEpoch = 99L)
        assertThat(m.encode()[0]).isEqualTo(AlarmMessage.EXTENDED_MARKER)
        assertThat(AlarmMessage.decode(m.encode())).isEqualTo(m)
        // The old decoder sees an unknown level and ignores the extended envelope.
        assertThat(AlarmLevel.entries.getOrNull(m.encode()[0].toInt())).isNull()
        assertThat(AlarmMessage.decode(byteArrayOf(2))).isEqualTo(AlarmMessage(AlarmLevel.WARNING, ""))
    }

    // ---- WatchStatus ---------------------------------------------------------------------------------------

    @Test fun watchStatusRoundTripsAndIsPinned() {
        for (g in GuardStatus.entries) assertThat(WatchStatus.decode(WatchStatus(g).encode())).isEqualTo(WatchStatus(g))
        assertThat(hex(WatchStatus(GuardStatus.RUNNING).encode())).isEqualTo("0101")
        // Trailing bytes from a later revision are ignored; unknown versions/statuses are rejected.
        assertThat(WatchStatus.decode(byteArrayOf(1, 2, 0x55))).isEqualTo(WatchStatus(GuardStatus.REFUSED))
        assertThat(WatchStatus.decode(byteArrayOf(1, 2, 0x00, 3, 0x55))).isEqualTo(WatchStatus(GuardStatus.REFUSED))
        assertThat(WatchStatus.decode(byteArrayOf(2, 1))).isNull()
        assertThat(WatchStatus.decode(byteArrayOf(1, 77))).isNull()
        assertThat(WatchStatus.decode(byteArrayOf(1))).isNull()
    }

    // ---- WatchAction payload -------------------------------------------------------------------------------

    @Test fun watchActionPayloadIsOneOrdinalByte() {
        // PhoneMessageService decodes `entries.getOrNull(data[0])`; PhoneLink sends `byteArrayOf(ordinal)`.
        for (a in WatchAction.entries) {
            val payload = byteArrayOf(a.ordinal.toByte())
            assertThat(WatchAction.entries.getOrNull(payload[0].toInt())).isEqualTo(a)
        }
    }

    // ---- Revision 4 LiveFrame flags: phone audio on a headset (the r4 dose floats follow the flags byte) ---------------------------------------------

    @Test fun r4HeadsetFlagsUseReservedBitsOnly() {
        assertThat(hex(sample.copy(phoneAudioOnHeadset = false).encode()).take(2 * LiveFrame.SIZE_R3)).isEqualTo(goldenR2 + "04")
        assertThat(hex(sample.copy(phoneAudioOnHeadset = true).encode()).take(2 * LiveFrame.SIZE_R3)).isEqualTo(goldenR2 + "0c")
        assertThat(hex(sample.copy(alarmAcknowledged = true, phoneAudioOnHeadset = true).encode()).take(2 * LiveFrame.SIZE_R3)).isEqualTo(goldenR2 + "0f")
        for (h in listOf(null, false, true)) for (ack in listOf(null, false, true)) {
            val f = sample.copy(alarmAcknowledged = ack, phoneAudioOnHeadset = h)
            assertThat(LiveFrame.decode(f.encode())).isEqualTo(f)
        }
        // An r3 decoder only looks at bits 0–1: the ack decodes unchanged.
        val flags = sample.copy(alarmAcknowledged = false, phoneAudioOnHeadset = true).encode()[LiveFrame.SIZE_R2].toInt()
        assertThat(flags and 0x01).isEqualTo(0x01)
        assertThat(flags and 0x02).isEqualTo(0)
        // r3 frames (no audio bits) decode as "unknown".
        assertThat(LiveFrame.decode(unhex(goldenR2 + "03"))!!.phoneAudioOnHeadset).isNull()
    }

    // ---- WatchStatus revision 2: watch speaker -------------------------------------------------------------

    @Test fun watchStatusWithAudioIsPinnedAndReadableByRevision1() {
        val a = WatchAudioStatus(WatchSpeakerMode.ALARMS_AND_READINGS, ticks = false, readings = true, alarms = true, tts = true)
        val bytes = WatchStatus(GuardStatus.RUNNING, a).encode()
        assertThat(hex(bytes)).isEqualTo("01011d02")
        assertThat(WatchStatus.decode(bytes)).isEqualTo(WatchStatus(GuardStatus.RUNNING, a))
        // A revision-1 phone: version check, guard at byte 1, trailing bytes ignored.
        assertThat(bytes.size >= 2 && bytes[0] == 1.toByte() && bytes[1] == GuardStatus.RUNNING.ordinal.toByte()).isTrue()
        // A revision-1 watch sends no audio.
        assertThat(WatchStatus.decode(byteArrayOf(1, 1))!!.audio).isNull()
        // Unknown mode ordinal from a later build: OFF.
        assertThat(WatchStatus.decode(byteArrayOf(1, 1, 0x01, 9))!!.audio!!.mode).isEqualTo(WatchSpeakerMode.OFF)
    }

    // ---- WatchSettingsMessage ------------------------------------------------------------------------------

    @Test fun watchSettingsLayoutIsPinned() {
        val m = WatchSettingsMessage(
            WatchSpeakerMode.EVERYTHING, 0x0102030405060708L, announceIntervalS = 60, announceMinChangePct = 20,
            announceItems = setOf(AnnounceItem.DOSE_RATE, AnnounceItem.TREND), unit = DoseRateUnit.NANO_SV_H,
        )
        assertThat(m.encode()).hasLength(WatchSettingsMessage.SIZE)
        assertThat(hex(m.encode())).isEqualTo("0103" + "0807060504030201" + "3c00" + "14" + "09" + "01" + "0b")
        assertThat(WatchSettingsMessage.decode(m.encode())).isEqualTo(m)
    }

    @Test fun watchSettingsDecodesShortAndFutureMessages() {
        val m = WatchSettingsMessage(WatchSpeakerMode.ALARMS, 5L)
        val short = m.encode().copyOf(WatchSettingsMessage.MIN_SIZE)
        assertThat(WatchSettingsMessage.decode(short)).isEqualTo(m)
        assertThat(WatchSettingsMessage.decode(m.encode() + byteArrayOf(1, 2, 3))).isEqualTo(m)
        val unknownMode = m.encode().also { it[1] = 42 }
        assertThat(WatchSettingsMessage.decode(unknownMode)!!.speaker).isNull()
        assertThat(WatchSettingsMessage.decode(m.encode().also { it[0] = 2 })).isNull()
        assertThat(WatchSettingsMessage.decode(ByteArray(9))).isNull()
    }

    @Test fun nullableSpeakerAndEmptyAnnouncementItemsRoundTrip() {
        val m = WatchSettingsMessage(null, 5L, announceItems = emptySet())
        assertThat(m.encode()[1].toInt() and 0xFF).isEqualTo(WatchSettingsMessage.UNKNOWN_SPEAKER_ORDINAL)
        val decoded = WatchSettingsMessage.decode(m.encode())!!
        assertThat(decoded).isEqualTo(m)
        assertThat(decoded.speaker).isNull()
        assertThat(decoded.announceItems).isEmpty()
    }
}
