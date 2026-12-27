package app.fieldtick.capture

import app.fieldtick.detector.Channel
import app.fieldtick.detector.FrameDirection
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.UUID

class RecorderTest {
    private var now = 0L
    private fun rec(limits: CaptureLimits = CaptureLimits()) = DetectorCaptureRecorder(CaptureTransport.BLE, limits, { now }, { 99 })

    @Test fun `timestamps are relative to start and markers are tagged`() {
        val r = rec(); now = 5_000; r.start()
        now = 5_250; r.recordFrame(FrameDirection.IN, "c1", byteArrayOf(1, 2))
        now = 6_000; val m = r.addMarker("mode_changed", "  to dose  ")
        assertThat(m).isEqualTo(CaptureMarker(1000, "mode_changed", "to dose"))
        val d = r.snapshot()
        assertThat(d.frames.single().tMs).isEqualTo(250)
        assertThat(d.frames.single().hex).isEqualTo("0102")
        assertThat(d.durationMs).isEqualTo(1000)
    }

    @Test fun `per stream cap does not starve other streams`() {
        val r = rec(CaptureLimits(maxStreamBytes = 10, maxTotalBytes = 100)); r.start()
        repeat(5) { r.recordFrame(FrameDirection.IN, "a", ByteArray(4)) }
        assertThat(r.recordFrame(FrameDirection.IN, "b", ByteArray(4))).isTrue()
        val d = r.snapshot()
        assertThat(d.frames.count { it.channel == "a" }).isEqualTo(2)
        assertThat(d.truncated).contains("stream:a")
    }

    @Test fun `total byte cap, frame count cap and oversize frame cut`() {
        val r = rec(CaptureLimits(maxTotalBytes = 20, maxFrames = 3, maxFrameBytes = 8, maxStreamBytes = 100)); r.start()
        assertThat(r.recordFrame(FrameDirection.IN, "a", ByteArray(12))).isTrue()   // cut to 8
        assertThat(r.snapshot().frames[0].size).isEqualTo(8)
        assertThat(r.snapshot().truncated).contains("frame_size")
        assertThat(r.recordFrame(FrameDirection.IN, "a", ByteArray(8))).isTrue()
        assertThat(r.recordFrame(FrameDirection.IN, "a", ByteArray(8))).isFalse()   // 24 > 20
        assertThat(r.snapshot().truncated).contains("total")
        val r2 = rec(CaptureLimits(maxFrames = 2)); r2.start()
        repeat(3) { r2.recordFrame(FrameDirection.IN, "a", byteArrayOf(1)) }
        assertThat(r2.snapshot().frames).hasSize(2)
        assertThat(r2.snapshot().truncated).contains("frames")
    }

    @Test fun `duration cap stops recording and flags it`() {
        val r = rec(CaptureLimits(maxDurationMs = 1_000)); now = 0; r.start()
        now = 900; assertThat(r.recordFrame(FrameDirection.IN, "a", byteArrayOf(1))).isTrue()
        assertThat(r.expired()).isFalse()
        now = 1_001; assertThat(r.recordFrame(FrameDirection.IN, "a", byteArrayOf(1))).isFalse()
        assertThat(r.expired()).isTrue()
        assertThat(r.snapshot().truncated).contains("duration")
    }

    @Test fun `marker and advertisement caps`() {
        val r = rec(CaptureLimits(maxMarkers = 2, maxAdvertisements = 2)); r.start()
        assertThat(r.addMarker("a")).isNotNull(); assertThat(r.addMarker("b")).isNotNull(); assertThat(r.addMarker("c")).isNull()
        repeat(5) { i -> r.recordAdvertisement(CaptureAdvertisement(0, "n$i", "x", -50)) }
        val d = r.snapshot()
        assertThat(d.advertisements).hasSize(2)
        assertThat(d.truncated).containsAtLeast("markers", "advertisements")
    }

    @Test fun `repeated identical advertisements are collapsed, rssi changes alone are not new`() {
        val r = rec(); r.start()
        r.recordAdvertisement(CaptureAdvertisement(0, "n", "a", -50))
        r.recordAdvertisement(CaptureAdvertisement(0, "n", "a", -70))
        r.recordAdvertisement(CaptureAdvertisement(0, "n", "a", -70, serviceUuids = listOf("x")))
        assertThat(r.snapshot().advertisements).hasSize(2)
    }

    @Test fun `tap records inbound and outbound traffic of a driver transport`() {
        val r = rec(); r.start()
        val u = UUID.fromString(NUS_TX)
        r.tap.onFrame(FrameDirection.IN, Channel.Gatt(u), byteArrayOf(9))
        r.tap.onFrame(FrameDirection.OUT, Channel.Stream, byteArrayOf(8))
        val f = r.snapshot().frames
        assertThat(f.map { it.channel }).containsExactly(NUS_TX, "stream").inOrder()
        assertThat(f.map { it.direction }).containsExactly(FrameDirection.IN, FrameDirection.OUT).inOrder()
    }

    @Test fun `note is bounded`() {
        val r = rec(CaptureLimits(maxNoteChars = 10)); r.setNotes("x".repeat(50))
        assertThat(r.snapshot().notes).hasLength(10)
    }
}
