package app.fieldtick.map

import androidx.compose.ui.graphics.toArgb
import app.fieldtick.designsystem.LevelColors
import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.Argb
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DoseColorScaleTest {
    private val abs = DoseColorScale()

    @Test
    fun `absolute bands follow alarm defaults`() {
        assertThat(abs.band(0.1)).isEqualTo(MapBand.CALM)
        assertThat(abs.band(0.3)).isEqualTo(MapBand.ELEVATED)
        assertThat(abs.band(0.99)).isEqualTo(MapBand.ELEVATED)
        assertThat(abs.band(1.0)).isEqualTo(MapBand.NOTICE)
        assertThat(abs.band(10.0)).isEqualTo(MapBand.WARNING)
        assertThat(abs.band(100.0)).isEqualTo(MapBand.DANGER)
        assertThat(abs.band(Double.NaN)).isEqualTo(MapBand.CALM)
        assertThat(abs.band(-1.0)).isEqualTo(MapBand.CALM)
    }

    @Test
    fun `ratio bands raise low absolute values when background known`() {
        val s = DoseColorScale(backgroundMicroSvH = 0.08)
        assertThat(s.band(0.08)).isEqualTo(MapBand.CALM)
        assertThat(s.band(0.13)).isEqualTo(MapBand.ELEVATED) // ×1.6
        assertThat(s.band(0.25)).isEqualTo(MapBand.NOTICE) // ×3.1
        assertThat(s.band(0.85)).isEqualTo(MapBand.WARNING) // ×10.6
        assertThat(s.band(150.0)).isEqualTo(MapBand.DANGER) // absolute wins
    }

    @Test
    fun `relative disabled ignores background`() {
        val s = DoseColorScale(AlarmConfig(relativeEnabled = false), backgroundMicroSvH = 0.08)
        assertThat(s.band(0.25)).isEqualTo(MapBand.CALM)
    }

    @Test
    fun `custom thresholds are honoured`() {
        val s = DoseColorScale(AlarmConfig(doseRateNotice = 0.5, doseRateWarning = 2.0, doseRateDanger = 5.0))
        assertThat(s.band(0.6)).isEqualTo(MapBand.NOTICE)
        assertThat(s.band(3.0)).isEqualTo(MapBand.WARNING)
        assertThat(s.band(6.0)).isEqualTo(MapBand.DANGER)
    }

    @Test
    fun `alarm level raises band`() {
        assertThat(abs.band(0.1, AlarmLevel.WARNING)).isEqualTo(MapBand.WARNING)
        assertThat(abs.band(20.0, AlarmLevel.NOTICE)).isEqualTo(MapBand.WARNING)
        assertThat(abs.band(0.1, AlarmLevel.CONNECTION_LOST)).isEqualTo(MapBand.CALM)
    }

    @Test
    fun `band colours match the design system`() {
        assertThat(abs.colorArgb(MapBand.CALM)).isEqualTo(LevelColors.calm.toArgb())
        assertThat(abs.colorArgb(MapBand.NOTICE)).isEqualTo(LevelColors.notice.toArgb())
        assertThat(abs.colorArgb(MapBand.WARNING)).isEqualTo(LevelColors.warning.toArgb())
        assertThat(abs.colorArgb(MapBand.DANGER)).isEqualTo(LevelColors.danger.toArgb())
    }

    @Test
    fun `heat colour hits anchors and saturates`() {
        assertThat(abs.heatColorArgb(0.01)).isEqualTo(HeatRamp.colorAt(0.0))
        assertThat(abs.heatColorArgb(0.3)).isEqualTo(HeatRamp.colorAt(1 / 4.0))
        assertThat(abs.heatColorArgb(1.0)).isEqualTo(HeatRamp.colorAt(2 / 4.0))
        assertThat(abs.heatColorArgb(1e6)).isEqualTo(HeatRamp.colorAt(1.0))
        // In-band gradient: 0.5 and 0.9 differ.
        assertThat(abs.heatColorArgb(0.5)).isNotEqualTo(abs.heatColorArgb(0.9))
        assertThat(abs.heatColorArgb(Double.NaN)).isEqualTo(HeatRamp.colorAt(0.0))
    }

    @Test
    fun `heat colour position is monotone`() {
        val s = DoseColorScale(backgroundMicroSvH = 0.1)
        var prev = -1.0
        var v = 0.01
        while (v < 1000) {
            val anchors = doubleArrayOf(0.12, 0.3, 1.0, 10.0, 100.0)
            val p = DoseColorScale.position(v, anchors)
            assertThat(p).isAtLeast(prev)
            prev = p
            v *= 1.3
        }
        // ratio cap: a ×1000 reading at low absolute dose stays ≤ WARNING colour
        assertThat(s.heatColorArgb(5.0)).isEqualTo(HeatRamp.colorAt(3 / 4.0))
    }

    @Test
    fun `hex and lerp`() {
        assertThat(Argb.hex(0xFF2E7D5B.toInt())).isEqualTo("#2E7D5B")
        assertThat(DoseColorScale.lerpArgb(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0.5)).isEqualTo(0xFF7F7F7F.toInt())
    }

    @Test
    fun `a disabled rung (zero threshold) does not colour everything`() {
        val s = DoseColorScale(alarm = AlarmConfig(doseRateDanger = 0.0, relativeHot = 0.0), backgroundMicroSvH = 0.08)
        assertThat(s.band(500.0)).isEqualTo(MapBand.WARNING)
        assertThat(s.band(0.1)).isEqualTo(MapBand.CALM)
        // x10 background is only NOTICE now that the hot rung is off.
        assertThat(s.band(0.9)).isEqualTo(MapBand.NOTICE)
    }
}
